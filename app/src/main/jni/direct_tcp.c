#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <time.h>

#include "lwip/etharp.h"
#include "lwip/init.h"
#include "lwip/netif.h"
#include "lwip/tcp.h"
#include "lwip/priv/tcp_priv.h"
#include "lwip/timeouts.h"
#include "netif/ethernet.h"

enum { ACTIVE = 1, CONNECTING = 0, PEER_CLOSED = 2, FAILED = -1 };
enum { FRAME_SIZE = 1514, FRAME_COUNT = 24 };

struct ethernet_frame {
    uint16_t length;
    uint8_t bytes[FRAME_SIZE];
};

// The Kotlin transport owns one session at a time and calls lwIP from one IO thread at a time.
static struct {
    struct netif interface;
    struct tcp_pcb *tcp;
    struct ethernet_frame transmit[FRAME_COUNT];
    uint8_t received[TCP_WND];
    unsigned tx_head;
    unsigned tx_count;
    unsigned rx_length;
    unsigned pending;
    int state;
    int attached;
} session;

static int initialized;
static uint32_t random_state = 1;

uint32_t pechek_lwip_random(void) {
    random_state ^= random_state << 13;
    random_state ^= random_state >> 17;
    random_state ^= random_state << 5;
    return random_state;
}

u32_t sys_now(void) {
    struct timespec value;
    clock_gettime(CLOCK_MONOTONIC, &value);
    return (u32_t)((uint64_t)value.tv_sec * 1000U + (uint64_t)value.tv_nsec / 1000000U);
}

static err_t enqueue_frame(struct netif *interface, struct pbuf *p) {
    (void)interface;
    if (session.tx_count == FRAME_COUNT || p->tot_len > FRAME_SIZE) return ERR_MEM;
    struct ethernet_frame *frame = &session.transmit[(session.tx_head + session.tx_count) % FRAME_COUNT];
    frame->length = p->tot_len;
    pbuf_copy_partial(p, frame->bytes, frame->length, 0);
    session.tx_count++;
    return ERR_OK;
}

static err_t initialize_interface(struct netif *interface) {
    const uint8_t *mac = interface->state;
    interface->name[0] = 'u';
    interface->name[1] = 'e';
    interface->output = etharp_output;
    interface->linkoutput = enqueue_frame;
    interface->hwaddr_len = ETH_HWADDR_LEN;
    memcpy(interface->hwaddr, mac, ETH_HWADDR_LEN);
    interface->mtu = 1500;
    interface->flags = NETIF_FLAG_BROADCAST | NETIF_FLAG_ETHARP | NETIF_FLAG_ETHERNET;
    return ERR_OK;
}

static err_t on_connect(void *arg, struct tcp_pcb *pcb, err_t error) {
    (void)arg;
    (void)pcb;
    session.state = error == ERR_OK ? ACTIVE : FAILED;
    return error;
}

static err_t on_sent(void *arg, struct tcp_pcb *pcb, u16_t length) {
    (void)arg;
    (void)pcb;
    session.pending = length <= session.pending ? session.pending - length : 0;
    return ERR_OK;
}

static void on_error(void *arg, err_t error) {
    (void)arg;
    (void)error;
    session.tcp = NULL; // The core already freed this PCB.
    session.state = FAILED;
}

static err_t on_receive(void *arg, struct tcp_pcb *pcb, struct pbuf *p, err_t error) {
    (void)arg;
    (void)pcb;
    if (error != ERR_OK) return error;
    if (p == NULL) {
        session.state = PEER_CLOSED;
        return ERR_OK;
    }
    if (p->tot_len > sizeof(session.received) - session.rx_length) return ERR_MEM;
    session.rx_length += pbuf_copy_partial(p, session.received + session.rx_length, p->tot_len, 0);
    pbuf_free(p);
    return ERR_OK;
}

JNIEXPORT jboolean JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_start(
        JNIEnv *env, jobject receiver, jbyteArray mac, jint seed, jint local_ip, jint peer_ip, jint printer_port) {
    (void)receiver;
    if (session.attached || (*env)->GetArrayLength(env, mac) != ETH_HWADDR_LEN ||
        printer_port < 1 || printer_port > 65535) return JNI_FALSE;
    if (seed != 0) random_state = (uint32_t)seed;
    if (!initialized) {
        lwip_init();
        initialized = 1;
    }
    memset(&session, 0, sizeof(session));
    uint8_t hardware_address[ETH_HWADDR_LEN];
    (*env)->GetByteArrayRegion(env, mac, 0, ETH_HWADDR_LEN, (jbyte *)hardware_address);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;

    ip4_addr_t local, mask, gateway;
    ip4_addr_set_u32(&local, lwip_htonl((uint32_t)local_ip));
    IP4_ADDR(&mask, 255, 255, 255, 0);
    IP4_ADDR(&gateway, 0, 0, 0, 0);
    if (!netif_add(&session.interface, &local, &mask, &gateway, hardware_address,
                   initialize_interface, ethernet_input)) return JNI_FALSE;
    session.attached = 1;
    session.interface.state = NULL;
    netif_set_up(&session.interface);
    netif_set_link_up(&session.interface);

    session.tcp = tcp_new_ip_type(IPADDR_TYPE_V4);
    if (!session.tcp) return JNI_FALSE;
    ip_addr_t address, peer;
    ip_addr_copy_from_ip4(address, local);
    ip_addr_set_ip4_u32(&peer, lwip_htonl((uint32_t)peer_ip));
    tcp_bind_netif(session.tcp, &session.interface);
    if (tcp_bind(session.tcp, &address, 0) != ERR_OK) return JNI_FALSE;
    tcp_nagle_disable(session.tcp);
    tcp_err(session.tcp, on_error);
    tcp_recv(session.tcp, on_receive);
    tcp_sent(session.tcp, on_sent);
    return tcp_connect(session.tcp, &peer, (u16_t)printer_port, on_connect) == ERR_OK ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_tick(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (session.attached) sys_check_timeouts();
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_receiveFrame(
        JNIEnv *env, jobject receiver, jbyteArray bytes, jint offset, jint length) {
    (void)receiver;
    if (!session.attached || length < 14 || length > FRAME_SIZE ||
        offset < 0 || offset > (*env)->GetArrayLength(env, bytes) - length) return -1;
    struct pbuf *p = pbuf_alloc(PBUF_RAW, (u16_t)length, PBUF_RAM);
    if (!p) return -1;
    (*env)->GetByteArrayRegion(env, bytes, offset, length, (jbyte *)p->payload);
    if ((*env)->ExceptionCheck(env)) {
        pbuf_free(p);
        return -1;
    }
    if (session.interface.input(p, &session.interface) != ERR_OK) pbuf_free(p);
    return 0;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_nextFrame(JNIEnv *env, jobject receiver, jbyteArray buffer) {
    (void)receiver;
    if (!session.tx_count) return 0;
    struct ethernet_frame *frame = &session.transmit[session.tx_head];
    if ((*env)->GetArrayLength(env, buffer) < frame->length) return -1;
    (*env)->SetByteArrayRegion(env, buffer, 0, frame->length, (const jbyte *)frame->bytes);
    if ((*env)->ExceptionCheck(env)) return -1;
    session.tx_head = (session.tx_head + 1) % FRAME_COUNT;
    session.tx_count--;
    return frame->length;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_queue(
        JNIEnv *env, jobject receiver, jbyteArray bytes, jint offset, jint length) {
    (void)receiver;
    if (session.state != ACTIVE || !session.tcp || offset < 0 || length < 0 ||
        offset > (*env)->GetArrayLength(env, bytes) - length) return -1;
    unsigned available = tcp_sndbuf(session.tcp);
    unsigned count = (unsigned)length < available ? (unsigned)length : available;
    if (count > TCP_MSS) count = TCP_MSS;
    if (count == 0) return 0;
    uint8_t buffer[TCP_MSS];
    (*env)->GetByteArrayRegion(env, bytes, offset, (jsize)count, (jbyte *)buffer);
    if ((*env)->ExceptionCheck(env)) return -1;
    err_t error = tcp_write(session.tcp, buffer, (u16_t)count, TCP_WRITE_FLAG_COPY);
    if (error == ERR_MEM) return 0;
    if (error != ERR_OK) return -1;
    session.pending += count;
    return (jint)count;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_flush(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (!session.tcp || session.state != ACTIVE) return -1;
    err_t result = tcp_output(session.tcp);
    return result == ERR_OK || result == ERR_MEM || result == ERR_BUF ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_pending(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    return (jint)session.pending;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_state(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    return session.state;
}

JNIEXPORT jint JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_readByte(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (!session.rx_length) return -1;
    int result = session.received[0];
    session.rx_length--;
    memmove(session.received, session.received + 1, session.rx_length);
    if (session.tcp) tcp_recved(session.tcp, 1);
    return result;
}

JNIEXPORT void JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_finish(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (session.tcp && (session.state == ACTIVE || session.state == PEER_CLOSED)) {
        tcp_shutdown(session.tcp, 0, 1);
    }
}

JNIEXPORT void JNICALL
Java_pechek_turbo_printer_ethernet_NativeDirectTcp_stop(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    if (!session.attached) return;
    if (session.tcp) {
        tcp_err(session.tcp, NULL);
        tcp_abandon(session.tcp, 0);
        session.tcp = NULL;
    }
    netif_remove(&session.interface);
    session.attached = 0;
    session.tx_count = 0;
}
