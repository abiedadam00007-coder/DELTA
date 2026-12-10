/*
 * DELTA DNS hook (guest side)
 * ============================
 * LD_PRELOAD library for the Ubuntu glibc guest that redirects hostname
 * resolution to DELTA's in-app DNS forwarder (127.0.0.1:25353, backed by
 * Android's netd resolver).
 *
 * Why: Android devices with Private DNS / app-firewall policies refuse
 * outbound port 53 from app processes, so the guest's glibc resolver
 * cannot reach public DNS servers. The DELTA app runs a tiny DNS forwarder
 * on a high loopback port; this hook turns getaddrinfo() calls into
 * forwarder queries. If the forwarder is unreachable, resolution falls
 * back to the real glibc getaddrinfo (dlsym RTLD_NEXT).
 *
 * Build (aarch64, no libc dependency — symbols resolve from the host
 * process at load time):
 *   zig cc -target aarch64-linux-musl -O2 -fno-stack-protector \
 *       -shared -o libdelta_dns.so dns_hook.c
 * (then verify with readelf -d that there is no DT_NEEDED libc entry)
 *
 * Scope v1: getaddrinfo only (covers curl, apt, npm, node, python, rust
 * reqwest/Bun — everything DELTA runs). Numeric hosts bypass the hook.
 */
#define _GNU_SOURCE
#include <sys/socket.h>
#include <sys/types.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <dlfcn.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <unistd.h>
#include <errno.h>
#include <stdint.h>
#include <time.h>

#define DELTA_DNS_PORT 25353
#define DELTA_QUERY_TIMEOUT_MS 2000
#define MAX_NAME 256

/* ------------------------------------------------------------------ */

static int delta_build_query(uint16_t id, const char *name, uint16_t qtype,
                             uint8_t *buf, int buflen) {
    int off = 12;
    buf[0] = (uint8_t)(id >> 8);   buf[1] = (uint8_t)(id & 0xFF);
    buf[2] = 0x01;                 buf[3] = 0x00;   /* RD */
    buf[4] = 0x00; buf[5] = 0x01;                  /* QDCOUNT=1 */
    buf[6] = 0x00; buf[7] = 0x00;                  /* ANCOUNT=0 */
    buf[8] = 0x00; buf[9] = 0x00;                  /* NSCOUNT=0 */
    buf[10] = 0x00; buf[11] = 0x00;                /* ARCOUNT=0 */

    const char *p = name;
    while (*p) {
        const char *dot = strchr(p, '.');
        size_t lablen = dot ? (size_t)(dot - p) : strlen(p);
        if (lablen == 0 || lablen > 63 || off + (int)lablen + 3 > buflen) return -1;
        buf[off++] = (uint8_t)lablen;
        memcpy(buf + off, p, lablen);
        off += (int)lablen;
        if (!dot) break;
        p = dot + 1;
    }
    buf[off++] = 0x00;
    if (off + 4 > buflen) return -1;
    buf[off++] = (uint8_t)(qtype >> 8);
    buf[off++] = (uint8_t)(qtype & 0xFF);
    buf[off++] = 0x00; buf[off++] = 0x01;          /* QCLASS=IN */
    return off;
}

/* Parse a forwarder response; extract the first RDATA of qtype.
 * Returns 1 and fills addr (4 bytes A / 16 bytes AAAA) on success. */
static int delta_parse_answer(const uint8_t *resp, int resplen, uint16_t qtype,
                              uint8_t *addr, int *addr_len) {
    if (resplen < 12) return 0;
    int ancount = (resp[6] << 8) | resp[7];
    if (ancount == 0) return 0;

    /* skip question section */
    int off = 12;
    while (off < resplen && resp[off] != 0) {
        if (resp[off] & 0xC0) { off += 1; break; }
        off += 1 + resp[off];
    }
    if (off < resplen && resp[off] == 0) off += 1;
    off += 4; /* qtype + qclass */

    int wanted = (qtype == 1) ? 4 : 16;
    for (int i = 0; i < ancount && off < resplen; i++) {
        /* NAME: pointer (2 bytes, common) or labels */
        if (off + 2 > resplen) return 0;
        if (resp[off] & 0xC0) {
            off += 2;
        } else {
            while (off < resplen && resp[off] != 0) {
                if (resp[off] & 0xC0) { off += 1; break; }
                off += 1 + resp[off];
            }
            if (off < resplen) off += 1;
        }
        if (off + 10 > resplen) return 0;
        uint16_t atype = (resp[off] << 8) | resp[off + 1];
        /* uint16_t aclass = (resp[off+2] << 8) | resp[off+3]; */
        uint32_t ttl = ((uint32_t)resp[off + 4] << 24) | ((uint32_t)resp[off + 5] << 16)
                     | ((uint32_t)resp[off + 6] << 8) | resp[off + 7];
        uint16_t rdlen = (resp[off + 8] << 8) | resp[off + 9];
        off += 10;
        (void)ttl;
        if (off + rdlen > resplen) return 0;
        if (atype == qtype && rdlen == (uint16_t)wanted) {
            memcpy(addr, resp + off, wanted);
            *addr_len = wanted;
            return 1;
        }
        off += rdlen;
    }
    return 0;
}

static uint16_t delta_next_id(void) {
    static uint16_t counter = 0;
    counter++;
    uint32_t seed = (uint32_t)time(NULL) ^ ((uint32_t)getpid() << 16) ^ counter;
    seed ^= seed >> 13;
    return (uint16_t)(seed & 0xFFFF);
}

/* One forwarder query. Returns 1 on success. */
static int delta_forward(const char *name, uint16_t qtype, uint8_t *addr, int *addr_len) {
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return 0;

    struct sockaddr_in server;
    memset(&server, 0, sizeof(server));
    server.sin_family = AF_INET;
    server.sin_port = htons(DELTA_DNS_PORT);
    server.sin_addr.s_addr = htonl(0x7F000001); /* 127.0.0.1 */

    struct timeval tv;
    tv.tv_sec = DELTA_QUERY_TIMEOUT_MS / 1000;
    tv.tv_usec = (DELTA_QUERY_TIMEOUT_MS % 1000) * 1000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    uint8_t query[512];
    uint16_t id = delta_next_id();
    int qlen = delta_build_query(id, name, qtype, query, (int)sizeof(query));
    if (qlen < 0) { close(fd); return 0; }

    int ok = 0;
    for (int attempt = 0; attempt < 2 && !ok; attempt++) {
        if (sendto(fd, query, (size_t)qlen, 0,
                   (struct sockaddr *)&server, sizeof(server)) < 0) break;
        uint8_t response[2048];
        ssize_t n = recv(fd, response, sizeof(response), 0);
        if (n <= 0) continue;
        /* match id */
        if (((uint16_t)response[0] << 8 | response[1]) != id) continue;
        uint16_t flags = (uint16_t)response[2] << 8 | response[3];
        if (flags & 0x0200) continue; /* server failure */
        ok = delta_parse_answer(response, (int)n, qtype, addr, addr_len);
    }
    close(fd);
    return ok;
}

static int delta_is_numeric(const char *name) {
    struct in_addr a4;
    struct in6_addr a6;
    return inet_pton(AF_INET, name, &a4) == 1 || inet_pton(AF_INET6, name, &a6) == 1;
}

/* Resolve a service name ("http", "443", …) to a port number.
 * Numeric first, then common services, then /etc/services (best effort). */
static int delta_service_port(const char *servname) {
    if (servname == NULL || *servname == '\0') return 0;
    char *end = NULL;
    long p = strtol(servname, &end, 10);
    if (end != NULL && *end == '\0' && p > 0 && p < 65536) return (int)p;
    if (!strcmp(servname, "http")) return 80;
    if (!strcmp(servname, "https")) return 443;
    if (!strcmp(servname, "dns") || !strcmp(servname, "domain")) return 53;
    if (!strcmp(servname, "ftp")) return 21;
    if (!strcmp(servname, "ssh")) return 22;
    if (!strcmp(servname, "smtp")) return 25;
    FILE *f = fopen("/etc/services", "r");
    if (f != NULL) {
        char line[256];
        int found = 0;
        while (!found && fgets(line, sizeof(line), f) != NULL) {
            if (line[0] == '#') continue;
            char name[64], ports[64];
            if (sscanf(line, "%63s %63s", name, ports) == 2 && !strcmp(name, servname)) {
                int sp = atoi(ports); /* "80/tcp" → 80 */
                if (sp > 0 && sp < 65536) found = sp;
            }
        }
        fclose(f);
        if (found) return found;
    }
    return 0;
}

/* ------------------------------------------------------------------ */

typedef int (*real_getaddrinfo_t)(const char *, const char *,
                                  const struct addrinfo *, struct addrinfo **);

int getaddrinfo(const char *nodename, const char *servname,
                const struct addrinfo *hints, struct addrinfo **res) {
    static real_getaddrinfo_t real_fn = NULL;
    if (real_fn == NULL) {
        real_fn = (real_getaddrinfo_t)dlsym(RTLD_NEXT, "getaddrinfo");
        if (real_fn == NULL) return EAI_SYSTEM;
    }

    /* Wildcard / bind requests and numeric hosts: real resolver. */
    if (nodename == NULL || *nodename == '\0' || delta_is_numeric(nodename)) {
        return real_fn(nodename, servname, hints, res);
    }
    if (strlen(nodename) >= MAX_NAME) {
        return real_fn(nodename, servname, hints, res);
    }

    /* What families does the caller accept? */
    int want_v4 = 1, want_v6 = 1;
    if (hints != NULL) {
        if (hints->ai_family == AF_INET) { want_v4 = 1; want_v6 = 0; }
        else if (hints->ai_family == AF_INET6) { want_v4 = 0; want_v6 = 1; }
        else if (hints->ai_family != AF_UNSPEC) {
            return real_fn(nodename, servname, hints, res);
        }
        if (hints->ai_flags & AI_NUMERICHOST) {
            return real_fn(nodename, servname, hints, res);
        }
    }

    uint8_t addr4[4] = {0}, addr6[16] = {0};
    int len4 = 0, len6 = 0;
    int got4 = want_v4 && delta_forward(nodename, 1, addr4, &len4);
    int got6 = want_v6 && delta_forward(nodename, 28, addr6, &len6);

    if (!got4 && !got6) {
        /* Forwarder unreachable or NXDOMAIN: fall back to the real path. */
        return real_fn(nodename, servname, hints, res);
    }

    /* Build the addrinfo chain: one record per resolved family. */
    struct addrinfo *first = NULL;
    struct addrinfo *tail = NULL;
    if (got4) {
        struct addrinfo *ai = (struct addrinfo *)calloc(1, sizeof(struct addrinfo));
        if (!ai) { freeaddrinfo(first); return EAI_MEMORY; }
        ai->ai_family = AF_INET;
        ai->ai_socktype = hints ? hints->ai_socktype : 0;
        ai->ai_protocol = hints ? hints->ai_protocol : 0;
        ai->ai_addrlen = sizeof(struct sockaddr_in);
        struct sockaddr_in *sa = (struct sockaddr_in *)calloc(1, ai->ai_addrlen);
        if (!sa) { free(ai); freeaddrinfo(first); return EAI_MEMORY; }
        sa->sin_family = AF_INET;
        memcpy(&sa->sin_addr, addr4, 4);
        int port4 = delta_service_port(servname);
        if (port4 > 0) sa->sin_port = htons((uint16_t)port4);
        ai->ai_addr = (struct sockaddr *)sa;
        ai->ai_canonname = NULL;
        if (tail) tail->ai_next = ai; else first = ai;
        tail = ai;
    }
    if (got6) {
        struct addrinfo *ai = (struct addrinfo *)calloc(1, sizeof(struct addrinfo));
        if (!ai) { freeaddrinfo(first); return EAI_MEMORY; }
        ai->ai_family = AF_INET6;
        ai->ai_socktype = hints ? hints->ai_socktype : 0;
        ai->ai_protocol = hints ? hints->ai_protocol : 0;
        ai->ai_addrlen = sizeof(struct sockaddr_in6);
        struct sockaddr_in6 *sa = (struct sockaddr_in6 *)calloc(1, ai->ai_addrlen);
        if (!sa) { free(ai); freeaddrinfo(first); return EAI_MEMORY; }
        sa->sin6_family = AF_INET6;
        memcpy(&sa->sin6_addr, addr6, 16);
        int port6 = delta_service_port(servname);
        if (port6 > 0) sa->sin6_port = htons((uint16_t)port6);
        ai->ai_addr = (struct sockaddr *)sa;
        ai->ai_canonname = NULL;
        if (tail) tail->ai_next = ai; else first = ai;
        tail = ai;
    }
    *res = first;
    return 0;
}