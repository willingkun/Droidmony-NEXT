// libbt_vendor.z.so（Level A 虚拟蓝牙控制器）：严格对齐原厂 libbt_vendor.z.so 的 ABI 与 opcode，
// 通过 UNIX socketpair 提供最小 H4 HCI 应答通道，读取 /dev/msh/bt 获取宿主蓝牙名称与开关状态，
// 防止 HarmonyOS bluetooth_service 因缺少 /dev/hwbt 打开失败而报错或转圈。
// 注意：非 root Android 普通应用无法直通蓝牙控制器 HCI/射频，本驱动仅用于基础状态桥接与协议栈保活。
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

extern "C" int HiLogPrint(int type, int level, unsigned domain, const char *tag, const char *fmt, ...);
#define LOG(...) HiLogPrint(3, 4, 0xD001550, "msh.bt", __VA_ARGS__)

// 按真机 libbt_vendor.z.so 反汇编精确核对的回调表偏移与 HC_BT_HDR 结构
struct BtVendorCallbacks {
    void (*fwcfg_cb)(int result);            // +0x00（未在原版中使用）
    void (*init_cb)(int result);             // +0x08：收到 0xfc32 完成事件后调用，0=成功
    void *(*alloc)(int size);                // +0x10
    void (*dealloc)(void *p_buf);            // +0x18
    uint8_t (*xmit_cb)(uint16_t op, void *); // +0x20
};

struct HcBtHdr {
    uint16_t event;
    uint16_t len;
    uint16_t offset;
    uint16_t layer_specific;
    uint8_t data[];
};

struct BtVendorInterface {
    size_t size;
    int (*init)(const BtVendorCallbacks *cb, unsigned char *local_bdaddr);
    int (*op)(int opcode, void *param);
    void (*cleanup)(void);
};

// 真机跳表实证（sub w9, w0, #2；cmp w9, #8）
enum {
    BT_OP_HCI_CHANNEL_OPEN = 2,
    BT_OP_HCI_CHANNEL_CLOSE = 3,
    BT_OP_INIT = 4,
    BT_OP_EVENT_CALLBACK = 10,
};

static pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
static const BtVendorCallbacks *g_cb = nullptr;
static uint8_t g_bd_addr[6] = {0x02, 0x6d, 0x73, 0x68, 0x00, 0x04};
static int g_host_fd = -1; // 交给 bluetooth_service 读写的一端
static int g_ctrl_fd = -1; // 虚拟控制器线程读写的一端
static bool g_running = false;
static pthread_t g_thr;
static bool g_thr_valid = false;
static char g_local_name[249] = "Droidmony HarmonyOS";

static void load_host_bt_locked() {
    int f = open("/dev/msh/bt", O_RDONLY | O_CLOEXEC);
    if (f < 0) return;
    char buf[1024];
    ssize_t n = read(f, buf, sizeof(buf) - 1);
    close(f);
    if (n <= 0) return;
    buf[n] = 0;
    for (char *l = buf; *l;) {
        char *e = strchr(l, '\n');
        if (e) *e = 0;
        char *v = strchr(l, '=');
        if (v) {
            *v++ = 0;
            if (!strcmp(l, "name") && v[0]) {
                strncpy(g_local_name, v, 248);
                g_local_name[248] = 0;
            }
        }
        if (!e) break;
        l = e + 1;
    }
}

static bool write_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n > 0) {
            p += n;
            len -= (size_t)n;
        } else if (n < 0 && errno == EINTR) {
            continue;
        } else {
            return false;
        }
    }
    return true;
}

static bool read_all(int fd, void *buf, size_t len) {
    uint8_t *p = (uint8_t *)buf;
    while (len > 0) {
        ssize_t n = read(fd, p, len);
        if (n > 0) {
            p += n;
            len -= (size_t)n;
        } else if (n < 0 && errno == EINTR) {
            continue;
        } else {
            return false;
        }
    }
    return true;
}

static bool send_cmd_complete(int fd, uint16_t opcode, const uint8_t *payload, size_t plen) {
    if (plen > 248) plen = 248;
    uint8_t evt[260];
    evt[0] = 0x04;                       // H4_EVT
    evt[1] = 0x0e;                       // Command Complete
    evt[2] = (uint8_t)(3 + plen);        // param len
    evt[3] = 0x01;                       // num_hci_cmd_pkts
    evt[4] = (uint8_t)(opcode & 0xff);
    evt[5] = (uint8_t)(opcode >> 8);
    if (plen > 0) memcpy(evt + 6, payload, plen);
    return write_all(fd, evt, 6 + plen);
}

static void handle_cmd(int fd, uint16_t opcode, const uint8_t *param, uint8_t plen) {
    uint8_t out[256] = {};
    switch (opcode) {
        case 0x0c03: // Reset
        case 0x0c01: // Set Event Mask
        case 0x0c05: // Set Event Filter
        case 0x0c16: // Write Connection Accept Timeout
        case 0x0c18: // Write Page Timeout
        case 0x0c1a: // Write Scan Enable
        case 0x0c24: // Write Class of Device
        case 0x0c45: // Write Simple Pairing Mode
        case 0x0c52: // Write Extended Inquiry Response
        case 0x0c56: // Write Inquiry Mode
        case 0x0c58: // Write Inquiry Transmit Power Level
        case 0x0c63: // Set Event Mask Page 2
        case 0x0c6d: // Write LE Host Support
        case 0x2001: // LE Set Event Mask
        case 0xfc32: // 厂商 Set BD_ADDR
            out[0] = 0x00;
            send_cmd_complete(fd, opcode, out, 1);
            break;
        case 0x0c13: // Change Local Name
            pthread_mutex_lock(&mu);
            if (plen > 0) {
                size_t cp = plen < 248 ? plen : 248;
                memcpy(g_local_name, param, cp);
                g_local_name[cp] = 0;
            }
            pthread_mutex_unlock(&mu);
            out[0] = 0x00;
            send_cmd_complete(fd, opcode, out, 1);
            break;
        case 0x0c14: { // Read Local Name
            out[0] = 0x00;
            pthread_mutex_lock(&mu);
            load_host_bt_locked();
            strncpy((char *)(out + 1), g_local_name, 248);
            pthread_mutex_unlock(&mu);
            send_cmd_complete(fd, opcode, out, 249);
            break;
        }
        case 0x1001: // Read Local Version Information (HCI/LMP 5.2)
            out[0] = 0x00;
            out[1] = 0x0b; // HCI Version 5.2
            out[2] = 0x00; out[3] = 0x00; // HCI Revision
            out[4] = 0x0b; // LMP Version 5.2
            out[5] = 0x0f; out[6] = 0x00; // Manufacturer (placeholder)
            out[7] = 0x00; out[8] = 0x00; // LMP Subversion
            send_cmd_complete(fd, opcode, out, 9);
            break;
        case 0x1002: // Read Local Supported Commands
            out[0] = 0x00;
            send_cmd_complete(fd, opcode, out, 65);
            break;
        case 0x1003: // Read Local Supported Features
            out[0] = 0x00;
            out[5] = 0x60; // BR/EDR not supported off, LE supported (bit 38)
            send_cmd_complete(fd, opcode, out, 9);
            break;
        case 0x1004: // Read Local Extended Features
            out[0] = 0x00;
            out[1] = plen > 0 ? param[0] : 0; // page
            out[2] = 0x01;                    // max page
            send_cmd_complete(fd, opcode, out, 11);
            break;
        case 0x1005: // Read Buffer Size
            out[0] = 0x00;
            out[1] = 0xfd; out[2] = 0x03; // ACL 1021 bytes
            out[3] = 0xff;                // SCO 255 bytes
            out[4] = 0x08; out[5] = 0x00; // 8 ACL packets
            out[6] = 0x04; out[7] = 0x00; // 4 SCO packets
            send_cmd_complete(fd, opcode, out, 8);
            break;
        case 0x1009: // Read BD_ADDR (小端逆序)
            out[0] = 0x00;
            pthread_mutex_lock(&mu);
            for (int i = 0; i < 6; i++) out[1 + i] = g_bd_addr[5 - i];
            pthread_mutex_unlock(&mu);
            send_cmd_complete(fd, opcode, out, 7);
            break;
        case 0x2002: // LE Read Buffer Size
            out[0] = 0x00;
            out[1] = 0xfb; out[2] = 0x00; // 251 bytes
            out[3] = 0x08;                // 8 packets
            send_cmd_complete(fd, opcode, out, 4);
            break;
        case 0x2003: // LE Read Local Supported Features
            out[0] = 0x00;
            out[1] = 0x3f; // 基础 LE 特性位
            send_cmd_complete(fd, opcode, out, 9);
            break;
        case 0x200f: // LE Read Filter Accept List Size
            out[0] = 0x00;
            out[1] = 16;
            send_cmd_complete(fd, opcode, out, 2);
            break;
        case 0x201c: // LE Read Supported States
            out[0] = 0x00;
            out[1] = 0xff;
            send_cmd_complete(fd, opcode, out, 9);
            break;
        case 0x2023: // LE Read Maximum Data Length
            out[0] = 0x00;
            out[1] = 0xfb; out[2] = 0x00;
            out[3] = 0x48; out[4] = 0x08;
            out[5] = 0xfb; out[6] = 0x00;
            out[7] = 0x48; out[8] = 0x08;
            send_cmd_complete(fd, opcode, out, 9);
            break;
        case 0x202a: // LE Read Resolving List Size
            out[0] = 0x00;
            out[1] = 8;
            send_cmd_complete(fd, opcode, out, 2);
            break;
        case 0x2036: // LE Read Number of Supported Advertising Sets
            out[0] = 0x00;
            out[1] = 1;
            send_cmd_complete(fd, opcode, out, 2);
            break;
        case 0x203a: // LE Read Maximum Advertising Data Length
            out[0] = 0x00;
            out[1] = 31; out[2] = 0;
            send_cmd_complete(fd, opcode, out, 3);
            break;
        default:
            out[0] = 0x00;
            send_cmd_complete(fd, opcode, out, 1);
            break;
    }
}

static void *ctrl_loop(void *arg) {
    int fd = (int)(intptr_t)arg;
    for (;;) {
        uint8_t type = 0;
        if (!read_all(fd, &type, 1)) break;
        if (type == 0x01) { // HCI CMD
            uint8_t hdr[3];
            if (!read_all(fd, hdr, 3)) break;
            uint16_t opcode = (uint16_t)hdr[0] | ((uint16_t)hdr[1] << 8);
            uint8_t plen = hdr[2];
            uint8_t param[256];
            if (plen > 0 && !read_all(fd, param, plen)) break;
            handle_cmd(fd, opcode, param, plen);
        } else if (type == 0x02) { // ACL：忽略并丢弃
            uint8_t hdr[4];
            if (!read_all(fd, hdr, 4)) break;
            uint16_t dlen = (uint16_t)hdr[2] | ((uint16_t)hdr[3] << 8);
            uint8_t sink[256];
            while (dlen > 0) {
                size_t chunk = dlen > sizeof(sink) ? sizeof(sink) : dlen;
                if (!read_all(fd, sink, chunk)) return nullptr;
                dlen -= (uint16_t)chunk;
            }
        } else if (type == 0x03) { // SCO
            uint8_t hdr[3];
            if (!read_all(fd, hdr, 3)) break;
            uint8_t dlen = hdr[2];
            uint8_t sink[256];
            if (dlen > 0 && !read_all(fd, sink, dlen)) break;
        }
    }
    return nullptr;
}

static void close_channel_locked() {
    if (g_ctrl_fd >= 0) {
        shutdown(g_ctrl_fd, SHUT_RDWR);
    }
    if (g_host_fd >= 0) {
        shutdown(g_host_fd, SHUT_RDWR);
    }
    if (g_thr_valid) {
        pthread_t t = g_thr;
        g_thr_valid = false;
        pthread_mutex_unlock(&mu);
        pthread_join(t, nullptr);
        pthread_mutex_lock(&mu);
    }
    if (g_ctrl_fd >= 0) { close(g_ctrl_fd); g_ctrl_fd = -1; }
    if (g_host_fd >= 0) { close(g_host_fd); g_host_fd = -1; }
    g_running = false;
}

static int bt_init(const BtVendorCallbacks *cb, unsigned char *local_bdaddr) {
    if (!cb) return -1;
    pthread_mutex_lock(&mu);
    close_channel_locked();
    g_cb = cb;
    if (local_bdaddr) {
        bool any = false;
        for (int i = 0; i < 6; i++) any |= local_bdaddr[i] != 0;
        if (any) memcpy(g_bd_addr, local_bdaddr, 6);
    }
    load_host_bt_locked();
    pthread_mutex_unlock(&mu);
    LOG("virtual bt vendor ready");
    return 0;
}

static int bt_op(int opcode, void *param) {
    pthread_mutex_lock(&mu);
    const BtVendorCallbacks *cb = g_cb;
    if (!cb) { pthread_mutex_unlock(&mu); return -1; }
    switch (opcode) {
        case BT_OP_HCI_CHANNEL_OPEN: {
            int *fds = (int *)param;
            if (!fds) { pthread_mutex_unlock(&mu); return -1; }
            close_channel_locked();
            int sv[2] = {-1, -1};
            if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, sv) != 0) {
                pthread_mutex_unlock(&mu);
                LOG("bt socketpair failed: %d", errno);
                return -1;
            }
            g_host_fd = sv[0];
            g_ctrl_fd = sv[1];
            g_running = true;
            if (pthread_create(&g_thr, nullptr, ctrl_loop, (void *)(intptr_t)g_ctrl_fd) == 0) {
                g_thr_valid = true;
            } else {
                close(g_host_fd); close(g_ctrl_fd);
                g_host_fd = g_ctrl_fd = -1; g_running = false;
                pthread_mutex_unlock(&mu);
                return -1;
            }
            for (int i = 0; i < 4; i++) fds[i] = g_host_fd;
            pthread_mutex_unlock(&mu);
            return 1; // 与原厂 libbt_vendor.z.so 一致：返回共享 fd 个数 1
        }
        case BT_OP_HCI_CHANNEL_CLOSE:
            close_channel_locked();
            pthread_mutex_unlock(&mu);
            return 0;
        case BT_OP_INIT: {
            uint8_t addr[6];
            memcpy(addr, g_bd_addr, 6);
            pthread_mutex_unlock(&mu);
            if (cb->alloc && cb->dealloc && cb->xmit_cb) {
                HcBtHdr *buf = (HcBtHdr *)cb->alloc(17);
                if (buf) {
                    buf->event = 0x2000;
                    buf->len = 9;
                    buf->offset = 0;
                    buf->layer_specific = 0;
                    buf->data[0] = 0x32;
                    buf->data[1] = 0xfc;
                    buf->data[2] = 0x06;
                    for (int i = 0; i < 6; i++) buf->data[3 + i] = addr[5 - i];
                    cb->xmit_cb(0xfc32, buf);
                    cb->dealloc(buf);
                    return 0;
                }
            }
            if (cb->init_cb) cb->init_cb(0);
            return 0;
        }
        case BT_OP_EVENT_CALLBACK: {
            pthread_mutex_unlock(&mu);
            HcBtHdr *evt = (HcBtHdr *)param;
            if (evt && cb->init_cb && evt->len > 5) {
                uint16_t cmd_op = (uint16_t)evt->data[3] | ((uint16_t)evt->data[4] << 8);
                if (cmd_op == 0xfc32) cb->init_cb(0);
            }
            return 0;
        }
        default:
            pthread_mutex_unlock(&mu);
            return 0;
    }
}

static void bt_cleanup() {
    pthread_mutex_lock(&mu);
    close_channel_locked();
    g_cb = nullptr;
    pthread_mutex_unlock(&mu);
}

extern "C" __attribute__((visibility("default"))) const BtVendorInterface BLUETOOTH_VENDOR_LIB_INTERFACE = {
    sizeof(BtVendorInterface),
    bt_init,
    bt_op,
    bt_cleanup,
};
