// SharkOS-CE camera helper. Runs as the adb shell user (see DashCamEngine), never inside the app process.
// Talks to the car's camera service (Qualcomm AIS / QCarCam) through BYD's vendor library.
// Struct layouts below are our own declarations of the binary interface, checked against the car's output.
//
// Usage:
//   sc list                          print the car's camera inputs
//   sc snap <inputId> <out.bmp>      grab one frame from one input and save it as a BMP (test tool)
//   sc record <root> <segSec> <fps> <kbps> <maxLoopMB> <id:name>...
// Safety: always stops, closes and uninitializes, even on timeout or signal. Never takes the master role.
#include <dlfcn.h>
#include <android/dlext.h>
#include <fcntl.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <string>
#include <vector>

namespace sc {
constexpr int NAME_LEN = 80, MAX_RES = 10, MAX_FMT = 5;
constexpr int HELPER_VERSION = 6;

struct Res { uint32_t width, height; float fps; };
struct Input {              // 320 bytes on this firmware (one more word than the public 4.7 layout)
    uint32_t desc;
    char name[NAME_LEN];
    char parent[NAME_LEN];
    Res res[MAX_RES];
    uint32_t numRes;
    uint32_t fmt[MAX_FMT];
    uint32_t numFmt;
    uint32_t flags;
    uint32_t extra;
};
static_assert(sizeof(Input) == 320, "input layout");
struct Plane { uint32_t width, height, stride, size; void* buf; };
struct Buffer { Plane planes[3]; uint32_t nPlanes; };
struct Buffers { uint32_t colorFmt; Buffer* buffers; uint32_t nBuffers; uint32_t flags; };
struct FrameInfo { int32_t idx; uint32_t flags; uint32_t seq; uint64_t ts, tsSys, sof; uint32_t field; };
constexpr uint32_t FMT_UYVY8 = 0x7080102;
constexpr uint32_t BUF_OS_HNDL = 1u << 4;
constexpr uint32_t BUF_CACHE = 1u << 1;

typedef int (*InitFn)(void*);
typedef int (*UninitFn)();
typedef int (*QueryFn)(Input*, unsigned, unsigned*);
typedef void* (*OpenFn)(uint32_t);
typedef int (*HndlFn)(void*);
typedef int (*SBuffersFn)(void*, Buffers*);
typedef int (*GetFrameFn)(void*, FrameInfo*, uint64_t, uint32_t);
typedef int (*ReleaseFn)(void*, uint32_t);
}  // namespace sc

typedef android_namespace_t* (*GetNsFn)(const char*);

static void* g_lib;
static sc::UninitFn g_uninit;
static sc::HndlFn g_stop, g_close;
static void* g_hndl;
static bool g_started, g_inited;

static void* openAis() {
    void* h = dlopen("/vendor/lib64/libais_client.so", RTLD_NOW);
    if (h) return h;
    void* dla = dlopen("libdl_android.so", RTLD_NOW);
    auto getns = (GetNsFn)dlsym(dla ? dla : RTLD_DEFAULT, "android_get_exported_namespace");
    if (!getns) return nullptr;
    android_namespace_t* ns = getns("sphal");
    if (!ns) return nullptr;
    android_dlextinfo ei = {};
    ei.flags = ANDROID_DLEXT_USE_NAMESPACE;
    ei.library_namespace = ns;
    return android_dlopen_ext("/vendor/lib64/libais_client.so", RTLD_NOW, &ei);
}

// Always called on exit paths and from signals in snap/list: stop, close, uninitialize.
static void cleanup() {
    if (g_hndl && g_started && g_stop) g_stop(g_hndl);
    g_started = false;
    if (g_hndl && g_close) g_close(g_hndl);
    g_hndl = nullptr;
    if (g_inited && g_uninit) g_uninit();
    g_inited = false;
}
static void onSignal(int) { cleanup(); _exit(2); }

static bool initAis() {
    g_lib = openAis();
    if (!g_lib) { printf("cannot load camera library\n"); return false; }
    auto init = (sc::InitFn)dlsym(g_lib, "qcarcam_initialize");
    g_uninit = (sc::UninitFn)dlsym(g_lib, "qcarcam_uninitialize");
    g_stop = (sc::HndlFn)dlsym(g_lib, "qcarcam_stop");
    g_close = (sc::HndlFn)dlsym(g_lib, "qcarcam_close");
    if (!init || !g_uninit || !g_stop || !g_close) {
        printf("camera library missing required symbols\n");
        return false;
    }
    alignas(8) char params[64] = {0};
    ((uint32_t*)params)[1] = 0x0407;           // API version 4.7
    *(const char**)(params + 8) = "sharkos";
    int r = init(params);
    if (r != 0) { printf("initialize failed %d\n", r); return false; }
    g_inited = true;
    return true;
}

static int cmdList() {
    if (!initAis()) return 1;
    auto query = (sc::QueryFn)dlsym(g_lib, "qcarcam_query_inputs");
    static sc::Input inputs[16];
    unsigned n = 0;
    int r = query(inputs, 16, &n);
    printf("query=%d n=%u\n", r, n);
    for (unsigned i = 0; i < n && i < 16; i++) {
        const sc::Input& in = inputs[i];
        printf("input id=%u res=%ux%u@%.0f fmt=0x%x flags=%u\n", in.desc, in.res[0].width, in.res[0].height, in.res[0].fps, in.fmt[0], in.flags);
    }
    cleanup();
    return 0;
}

// --- ion buffer allocation (Linux 5.4 qgki legacy ion ABI) ---
struct IonAlloc { uint64_t len; uint32_t heapMask; uint32_t flags; int32_t fd; uint32_t unused; };
#define ION_IOC_ALLOC _IOWR('I', 0, IonAlloc)

static int ionAlloc(int ionFd, size_t len, uint32_t heapMask) {
    IonAlloc a = {};
    a.len = len; a.heapMask = heapMask; a.flags = 1 /* cached */;
    if (ioctl(ionFd, ION_IOC_ALLOC, &a) < 0) return -1;
    return a.fd;
}

static void writeBmpFromUyvy(const char* path, const uint8_t* p, int w, int h, int stride) {
    FILE* f = fopen(path, "wb");
    if (!f) { printf("cannot write %s\n", path); return; }
    int row = (w * 3 + 3) & ~3;
    uint32_t sz = 54 + row * h;
    uint8_t hdr[54] = {'B', 'M'};
    memcpy(hdr + 2, &sz, 4);
    uint32_t off = 54, dib = 40;
    memcpy(hdr + 10, &off, 4); memcpy(hdr + 14, &dib, 4);
    int32_t W = w, H = h;                      // positive height = bottom-up; we write rows bottom-up
    memcpy(hdr + 18, &W, 4); memcpy(hdr + 22, &H, 4);
    hdr[26] = 1; hdr[28] = 24;
    fwrite(hdr, 1, 54, f);
    std::vector<uint8_t> line(row);
    for (int y = h - 1; y >= 0; y--) {
        const uint8_t* s = p + (size_t)y * stride;
        for (int x = 0; x < w; x += 2) {
            int u = s[x * 2] - 128, y0 = s[x * 2 + 1], v = s[x * 2 + 2] - 128, y1 = s[x * 2 + 3];
            for (int k = 0; k < 2; k++) {
                int Y = k ? y1 : y0;
                int r = Y + ((1436 * v) >> 10), g = Y - ((352 * u + 731 * v) >> 10), b = Y + ((1815 * u) >> 10);
                auto cl = [](int c) { return (uint8_t)(c < 0 ? 0 : c > 255 ? 255 : c); };
                line[(x + k) * 3] = cl(b); line[(x + k) * 3 + 1] = cl(g); line[(x + k) * 3 + 2] = cl(r);
            }
        }
        fwrite(line.data(), 1, row, f);
    }
    fclose(f);
}

static int cmdSnap(uint32_t id, const char* out) {
    alarm(20);   // hard stop: the handler releases the camera
    if (!initAis()) return 1;
    auto query = (sc::QueryFn)dlsym(g_lib, "qcarcam_query_inputs");
    static sc::Input inputs[16];
    unsigned n = 0;
    query(inputs, 16, &n);
    const sc::Input* in = nullptr;
    for (unsigned i = 0; i < n && i < 16; i++) if (inputs[i].desc == id) in = &inputs[i];
    if (!in || !in->numRes) { printf("input %u not available\n", id); cleanup(); return 1; }
    int W = in->res[0].width, H = in->res[0].height, stride = W * 2;
    size_t bytes = (size_t)stride * H;
    const int NBUF = 3;

    int ionFd = open("/dev/ion", O_RDONLY);
    if (ionFd < 0) { perror("open /dev/ion"); cleanup(); return 1; }
    std::vector<int> fds(NBUF, -1);
    std::vector<uint8_t*> maps(NBUF, nullptr);
    uint32_t heaps[] = {1u << 25, 1u << 0, 1u << 21};
    uint32_t heapUsed = 0;
    for (uint32_t hm : heaps) {
        int fd = ionAlloc(ionFd, bytes, hm);
        if (fd >= 0) { close(fd); heapUsed = hm; break; }
    }
    if (!heapUsed) { printf("ion alloc failed: %s\n", strerror(errno)); cleanup(); return 1; }
    printf("ion heap mask 0x%x\n", heapUsed);
    sc::Buffer bufs[NBUF] = {};
    for (int i = 0; i < NBUF; i++) {
        fds[i] = ionAlloc(ionFd, bytes, heapUsed);
        maps[i] = (uint8_t*)mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fds[i], 0);
        if (fds[i] < 0 || maps[i] == MAP_FAILED) { printf("buffer %d alloc/map failed\n", i); cleanup(); return 1; }
        bufs[i].nPlanes = 1;
        bufs[i].planes[0] = {(uint32_t)W, (uint32_t)H, (uint32_t)stride, (uint32_t)bytes, (void*)(intptr_t)fds[i]};
    }
    sc::Buffers b = {sc::FMT_UYVY8, bufs, NBUF, sc::BUF_OS_HNDL | sc::BUF_CACHE};

    auto open_ = (sc::OpenFn)dlsym(g_lib, "qcarcam_open");
    auto sbuf = (sc::SBuffersFn)dlsym(g_lib, "qcarcam_s_buffers");
    auto start = (sc::HndlFn)dlsym(g_lib, "qcarcam_start");
    auto getf = (sc::GetFrameFn)dlsym(g_lib, "qcarcam_get_frame");
    auto rel = (sc::ReleaseFn)dlsym(g_lib, "qcarcam_release_frame");

    g_hndl = open_(id);
    printf("open=%p\n", g_hndl);
    if (!g_hndl) { cleanup(); return 1; }
    int r = sbuf(g_hndl, &b);
    printf("s_buffers=%d\n", r);
    if (r != 0) { cleanup(); return 1; }
    r = start(g_hndl);
    printf("start=%d\n", r);
    if (r != 0) { cleanup(); return 1; }
    g_started = true;
    int rc = 1;
    for (int tries = 0; tries < 20; tries++) {
        sc::FrameInfo fi = {};
        r = getf(g_hndl, &fi, 1000000000ull, 0);
        if (r != 0) { printf("get_frame=%d\n", r); continue; }
        printf("frame idx=%d seq=%u ts=%llu\n", fi.idx, fi.seq, (unsigned long long)fi.ts);
        if (tries >= 3 && fi.idx >= 0 && fi.idx < NBUF) {      // skip the first few frames while the sensor settles
            writeBmpFromUyvy(out, maps[fi.idx], W, H, stride);
            printf("saved %s (%dx%d)\n", out, W, H);
            rc = 0;
            rel(g_hndl, fi.idx);
            break;
        }
        if (fi.idx >= 0) rel(g_hndl, fi.idx);
    }
    cleanup();
    for (int i = 0; i < NBUF; i++) { munmap(maps[i], bytes); close(fds[i]); }
    close(ionFd);
    return rc;
}

// ======================= recorder =======================
// sc record <rootDir> <segmentSec> <fps> <bitrateKbps> <maxLoopMB> <id:name> [<id:name> ...]
// Writes <rootDir>/loop/<tripId>/<name>/<YYYYmmdd_HHMMSS>.mp4 (1 file per segment, H.264, no audio) and
// <rootDir>/status.json once a second. Stops cleanly on SIGTERM/SIGINT. Oldest loop clips are deleted past maxLoopMB.
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>
#include <media/NdkMediaMuxer.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <dirent.h>
#include <time.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <atomic>
#include <algorithm>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <thread>
#include <map>

static std::atomic<bool> g_stopRec{false};
static std::atomic<int> g_camThreadsDone{0};
static void onStopSignal(int) { g_stopRec = true; }
static std::atomic<int> g_rotateGen{0};
static void onRotateSignal(int) { g_rotateGen++; }
// SIGUSR2 = "take a photo": every camera thread writes one full-size frame to <root>/photos/raw/<stamp>_<cam>.bmp.
static std::atomic<int> g_photoGen{0};
static void onPhotoSignal(int) { g_photoGen++; }

struct CamCfg { uint32_t id; std::string name; };
// liveOnly: `sc live` — cameras open for the live view only; nothing is encoded or saved.
struct RecCfg { std::string root, trip; int segSec = 60, fps = 15; int bitrate = 3000000; long long maxLoopBytes = 8LL << 30; bool liveOnly = false; };
static RecCfg g_cfg;
static std::mutex g_lock;                         // guards qcarcam open/stop/close and g_lastError
static std::mutex g_trimLock;                     // guards trimLoop so cameras never race unlinking old clips
static std::map<std::string, std::atomic<long long>> g_frames;
static std::atomic<long long> g_bytesWritten{0};
static std::string g_lastError;

static int64_t monoNs() {
    timespec ts = {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

// CLOCK_BOOTTIME keeps counting while the unit is suspended, CLOCK_MONOTONIC doesn't: the gap between them grows only
// when the head unit has slept, which only happens with the car off.
static int64_t bootNs() {
    timespec ts = {};
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

// ---------------- live view stream ----------------
// Small RGB565 frames (1/3 size) served on 127.0.0.1 to the launcher while it shows the Live tab. Frames are only built
// while a client is connected, and network sends run on their own threads so a slow client never delays recording.
// Client sends "<token> <camName>\n"; server then sends frames: "SCLV" u16 w, u16 h, u32 seq, u32 len, len bytes.
struct LiveSlot {
    std::mutex m;
    std::condition_variable cv;
    std::vector<uint8_t> frame;
    int w = 0, h = 0;
    uint32_t seq = 0;
    std::atomic<int> clients{0};
};
static std::map<std::string, std::unique_ptr<LiveSlot>> g_live;   // filled before threads start, never mutated after
static std::string g_liveToken;
static int g_liveFd = -1;
static constexpr int LIVE_FPS = 15;

static void buildLiveRgb565(std::vector<uint8_t>& out, int& w, int& h, const uint8_t* p, int srcW, int srcH, int stride) {
    const int step = 2;      // 1/2 size (960x650): the Live tiles are large now, 1/3 size looked soft
    w = (srcW / step) & ~1; h = (srcH / step) & ~1;
    out.resize((size_t)w * h * 2);
    auto cl = [](int c) -> int { return c < 0 ? 0 : c > 255 ? 255 : c; };
    uint16_t* dst = (uint16_t*)out.data();
    for (int y = 0; y < h; y++) {
        const uint8_t* s = p + (size_t)(y * step) * stride;
        for (int x = 0; x < w; x++) {
            int sx = x * step, px = sx & ~1;
            int u = s[px * 2] - 128, v = s[px * 2 + 2] - 128, Y = s[sx * 2 + 1];
            int r = cl(Y + ((1436 * v) >> 10)), g = cl(Y - ((352 * u + 731 * v) >> 10)), b = cl(Y + ((1815 * u) >> 10));
            *dst++ = (uint16_t)(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
        }
    }
}

static bool sendAll(int fd, const void* data, size_t len) {
    const uint8_t* p = (const uint8_t*)data;
    while (len > 0) {
        ssize_t n = send(fd, p, len, MSG_NOSIGNAL);
        if (n <= 0) { if (n < 0 && errno == EINTR) continue; return false; }
        p += n; len -= (size_t)n;
    }
    return true;
}

static void liveClient(int fd) {
    timeval tv = {3, 0};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
    int one = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    char req[160] = {0};
    size_t got = 0;
    while (got < sizeof req - 1) {
        ssize_t n = recv(fd, req + got, 1, 0);
        if (n <= 0) { close(fd); return; }
        if (req[got] == '\n') { req[got] = 0; break; }
        got++;
    }
    std::string line(req), tok, cam;
    size_t sp = line.find(' ');
    if (sp != std::string::npos) { tok = line.substr(0, sp); cam = line.substr(sp + 1); }
    auto it = g_live.find(cam);
    if (tok.empty() || tok != g_liveToken || it == g_live.end()) { close(fd); return; }
    LiveSlot& s = *it->second;
    s.clients++;
    std::vector<uint8_t> local;
    uint32_t seen = 0;
    while (!g_stopRec.load()) {
        int w, h; uint32_t seq;
        {
            std::unique_lock<std::mutex> l(s.m);
            if (!s.cv.wait_for(l, std::chrono::seconds(1), [&] { return s.seq != seen || g_stopRec.load(); })) {
                continue;   // no frame within 1 s (camera reopening): keep the connection, keep waiting
            }
            if (g_stopRec.load()) break;
            local.assign(s.frame.begin(), s.frame.end());   // copy (~0.5 MB) so several viewers can share one camera
            w = s.w; h = s.h; seq = seen = s.seq;
        }
        if (local.empty()) continue;
        uint8_t hdr[16] = {'S', 'C', 'L', 'V'};
        uint16_t W = (uint16_t)w, H = (uint16_t)h; uint32_t len = (uint32_t)local.size();
        memcpy(hdr + 4, &W, 2); memcpy(hdr + 6, &H, 2); memcpy(hdr + 8, &seq, 4); memcpy(hdr + 12, &len, 4);
        if (!sendAll(fd, hdr, sizeof hdr) || !sendAll(fd, local.data(), local.size())) break;
    }
    s.clients--;
    close(fd);
}

static void liveAcceptLoop() {
    while (!g_stopRec.load()) {
        int c = accept(g_liveFd, nullptr, nullptr);
        if (c < 0) { if (g_stopRec.load()) break; usleep(200000); continue; }
        std::thread(liveClient, c).detach();
    }
}

static bool startLiveServer(int port) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return false;
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    sockaddr_in a = {};
    a.sin_family = AF_INET; a.sin_port = htons((uint16_t)port); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(fd, (sockaddr*)&a, sizeof a) != 0 || listen(fd, 8) != 0) { close(fd); return false; }
    g_liveFd = fd;
    std::thread(liveAcceptLoop).detach();
    return true;
}

static void sleepInterruptibleMs(int ms) {
    for (int elapsed = 0; elapsed < ms && !g_stopRec.load(); elapsed += 100) {
        usleep(100000);
    }
}

static void setError(const std::string& msg) {
    std::lock_guard<std::mutex> l(g_lock);
    g_lastError = msg;
}

static void clearErrorIf(const std::string& prefix) {
    std::lock_guard<std::mutex> l(g_lock);
    if (g_lastError.compare(0, prefix.size(), prefix) == 0) g_lastError.clear();
}

static void mkdirs(const std::string& p) {
    for (size_t i = 1; i <= p.size(); i++)
        if (i == p.size() || p[i] == '/') mkdir(p.substr(0, i).c_str(), 0775);
}

static std::string stamp() {
    time_t t = time(nullptr); tm lt; localtime_r(&t, &lt);
    char b[32]; strftime(b, sizeof b, "%Y%m%d_%H%M%S", &lt); return b;
}

static std::string jsonEscape(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (char c : s) {
        if (c == '"' || c == '\\') { out.push_back('\\'); out.push_back(c); }
        else if ((unsigned char)c >= 0x20) out.push_back(c);
    }
    return out;
}

// Deletes the oldest loop clips until the loop folder is under the byte limit.
static void trimLoop() {
    std::lock_guard<std::mutex> tl(g_trimLock);
    struct F { std::string path; long long size; };
    std::vector<F> files;
    std::string loop = g_cfg.root + "/loop";
    long long total = 0;
    DIR* d1 = opendir(loop.c_str());
    if (!d1) return;
    while (dirent* t = readdir(d1)) {
        if (t->d_name[0] == '.') continue;
        std::string tp = loop + "/" + t->d_name;
        { struct stat ks; if (stat((tp + "/.keep").c_str(), &ks) == 0) continue; }   // kept trips are never deleted
        DIR* d2 = opendir(tp.c_str());
        if (!d2) continue;
        while (dirent* c = readdir(d2)) {
            if (c->d_name[0] == '.') continue;
            std::string cp = tp + "/" + c->d_name;
            DIR* d3 = opendir(cp.c_str());
            if (!d3) continue;
            while (dirent* f = readdir(d3)) {
                std::string n = f->d_name;
                if (n.size() < 5 || n.substr(n.size() - 4) != ".mp4") continue;
                struct stat st;
                std::string fp = cp + "/" + n;
                if (stat(fp.c_str(), &st) == 0) { files.push_back({fp, (long long)st.st_size}); total += st.st_size; }
            }
            closedir(d3);
        }
        closedir(d2);
    }
    closedir(d1);
    // Also keep a floor of free space so BYD's own apps and updates never run out of storage.
    long long freeBytes = 1LL << 60;
    { struct statvfs sv; if (statvfs(g_cfg.root.c_str(), &sv) == 0) freeBytes = (long long)sv.f_bavail * (long long)sv.f_frsize; }
    const long long MIN_FREE = 6LL << 30;
    bool lowSpace = freeBytes < MIN_FREE;
    if (total <= g_cfg.maxLoopBytes && !lowSpace) return;
    // names embed trip id and time; sort by the clip file name (time) so the oldest goes first
    std::sort(files.begin(), files.end(), [](const F& a, const F& b) {
        std::string an = a.path.substr(a.path.rfind('/') + 1), bn = b.path.substr(b.path.rfind('/') + 1);
        return an < bn;
    });
    for (auto& f : files) {
        if (total <= g_cfg.maxLoopBytes && freeBytes >= MIN_FREE) break;
        if (unlink(f.path.c_str()) == 0) { total -= f.size; freeBytes += f.size; }
    }
}

// Deletes unfinished ".rec" clips left behind when a previous recorder was killed.
static void cleanPartial() {
    std::string loop = g_cfg.root + "/loop";
    DIR* d1 = opendir(loop.c_str());
    if (!d1) return;
    while (dirent* t = readdir(d1)) {
        if (t->d_name[0] == '.') continue;
        std::string tp = loop + "/" + t->d_name;
        DIR* d2 = opendir(tp.c_str());
        if (!d2) continue;
        while (dirent* c = readdir(d2)) {
            if (c->d_name[0] == '.') continue;
            std::string cp = tp + "/" + c->d_name;
            DIR* d3 = opendir(cp.c_str());
            if (!d3) continue;
            while (dirent* f = readdir(d3)) {
                std::string n = f->d_name;
                if (n.size() > 4 && n.substr(n.size() - 4) == ".rec") unlink((cp + "/" + n).c_str());
            }
            closedir(d3);
        }
        closedir(d2);
    }
    closedir(d1);
}

static void writeStatus(const std::vector<CamCfg>& cams, bool running) {
    // Live-only mode reports in its own file, so the app never mistakes it for a recording.
    std::string p = g_cfg.root + (g_cfg.liveOnly ? "/preview.json" : "/status.json"), tmp = p + ".tmp";
    FILE* f = fopen(tmp.c_str(), "w");
    if (!f) return;
    fprintf(f, "{\"ver\":%d,\"running\":%s,\"pid\":%d,\"trip\":\"%s\",\"segSec\":%d,\"fps\":%d,\"updated\":%lld,\"bytes\":%lld,\"cams\":{",
            sc::HELPER_VERSION, running ? "true" : "false", (int)getpid(), g_cfg.trip.c_str(), g_cfg.segSec, g_cfg.fps, (long long)time(nullptr), g_bytesWritten.load());
    bool first = true;
    for (auto& c : cams) {
        auto it = g_frames.find(c.name);
        long long cnt = (it != g_frames.end()) ? it->second.load() : 0;
        fprintf(f, "%s\"%s\":%lld", first ? "" : ",", c.name.c_str(), cnt);
        first = false;
    }
    fprintf(f, "}");
    {
        std::lock_guard<std::mutex> l(g_lock);
        fprintf(f, ",\"error\":\"%s\"", jsonEscape(g_lastError).c_str());
    }
    fprintf(f, "}\n");
    fclose(f);
    rename(tmp.c_str(), p.c_str());
}

// Builds a small 1/6-size BMP in RAM so the QCarCam buffer can be released before doing disk I/O.
static void buildPreviewBmp(std::vector<uint8_t>& out, const uint8_t* p, int srcW, int srcH, int stride) {
    const int step = 6, w = (srcW / step) & ~1, h = srcH / step;
    int row = (w * 3 + 3) & ~3;
    uint32_t sz = 54 + (uint32_t)(row * h), off = 54, dib = 40;
    out.resize(sz);
    memset(out.data(), 0, 54);
    out[0] = 'B'; out[1] = 'M';
    memcpy(out.data() + 2, &sz, 4); memcpy(out.data() + 10, &off, 4); memcpy(out.data() + 14, &dib, 4);
    int32_t W = w, H = h;
    memcpy(out.data() + 18, &W, 4); memcpy(out.data() + 22, &H, 4);
    out[26] = 1; out[28] = 24;
    auto cl = [](int c) -> uint8_t { return (uint8_t)(c < 0 ? 0 : c > 255 ? 255 : c); };
    uint8_t* dst = out.data() + 54;
    for (int y = h - 1; y >= 0; y--) {
        const uint8_t* s = p + (size_t)(y * step) * stride;
        memset(dst, 0, row);
        for (int x = 0; x < w; x += 2) {
            int sx = x * step;
            int u = s[sx * 2] - 128, v = s[sx * 2 + 2] - 128;
            int y0 = s[sx * 2 + 1], y1 = s[(sx + step) * 2 + 1];
            for (int k = 0; k < 2; k++) {
                int Y = k ? y1 : y0;
                dst[(x + k) * 3] = cl(Y + ((1815 * u) >> 10));
                dst[(x + k) * 3 + 1] = cl(Y - ((352 * u + 731 * v) >> 10));
                dst[(x + k) * 3 + 2] = cl(Y + ((1436 * v) >> 10));
            }
        }
        dst += row;
    }
}

static void flushPreviewBmp(const std::string& path, const std::vector<uint8_t>& buf) {
    if (buf.empty()) return;
    std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) return;
    size_t written = fwrite(buf.data(), 1, buf.size(), f);
    fclose(f);
    if (written == buf.size()) rename(tmp.c_str(), path.c_str());
    else unlink(tmp.c_str());
}

// Segmented MP4 writer fed from the encoder's output.
struct Segmenter {
    std::string dir; AMediaFormat* fmt = nullptr; AMediaMuxer* mux = nullptr; int fd = -1; int track = -1;
    std::string tmpPath, finalPath; int64_t segStartPts = -1; int64_t lastPts = -1; int64_t samples = 0;
    bool segOpen = false; int seenGen = 0;

    void open() {
        std::string base = stamp();
        std::string name = base;
        struct stat st;
        for (int suffix = 1; stat((dir + "/" + name + ".mp4").c_str(), &st) == 0 && suffix < 10; suffix++) {
            name = base + "_" + std::to_string(suffix);
        }
        finalPath = dir + "/" + name + ".mp4";
        tmpPath = dir + "/" + name + ".rec";
        fd = ::open(tmpPath.c_str(), O_CREAT | O_RDWR | O_TRUNC, 0664);
        if (fd < 0) { segOpen = false; return; }
        mux = AMediaMuxer_new(fd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4);
        if (!mux) { ::close(fd); fd = -1; unlink(tmpPath.c_str()); segOpen = false; return; }
        track = AMediaMuxer_addTrack(mux, fmt);
        if (track < 0 || AMediaMuxer_start(mux) != AMEDIA_OK) {
            AMediaMuxer_delete(mux); mux = nullptr;
            ::close(fd); fd = -1;
            unlink(tmpPath.c_str());
            segOpen = false;
            return;
        }
        segOpen = true;
        segStartPts = -1;
        lastPts = -1;
        samples = 0;
    }

    void close() {
        if (!segOpen) return;
        bool valid = samples > 0;
        if (valid) {
            if (AMediaMuxer_stop(mux) != AMEDIA_OK) valid = false;
        }
        AMediaMuxer_delete(mux); mux = nullptr;
        ::close(fd); fd = -1;
        segOpen = false;
        if (valid) {
            rename(tmpPath.c_str(), finalPath.c_str());
            trimLoop();
        } else {
            unlink(tmpPath.c_str());
        }
    }

    void sample(const uint8_t* data, AMediaCodecBufferInfo* info, int segSec) {
        bool key = (info->flags & 1 /*SYNC_FRAME*/) != 0;
        bool rotateNow = key && seenGen != g_rotateGen.load();
        if (key) seenGen = g_rotateGen.load();
        if (segOpen && key && segStartPts >= 0 && (rotateNow || (info->presentationTimeUs - segStartPts) >= (int64_t)segSec * 1000000)) close();
        if (!segOpen) { if (!key) return; open(); if (!segOpen) return; }
        if (segStartPts < 0) segStartPts = info->presentationTimeUs;
        AMediaCodecBufferInfo out = *info;
        out.presentationTimeUs -= segStartPts;
        if (out.presentationTimeUs <= lastPts) out.presentationTimeUs = lastPts + 1;
        lastPts = out.presentationTimeUs;
        if (AMediaMuxer_writeSampleData(mux, track, data, &out) == AMEDIA_OK) {
            samples++;
            g_bytesWritten += info->size;
        }
    }
};

// Returns false if the codec encountered a fatal error (e.g. -38 / reclaimed after sleep) so the caller can recreate it.
static bool drainEncoder(AMediaCodec* codec, Segmenter& seg, bool untilEos, const std::string& camName) {
    int waits = 0;
    int iters = 0;
    for (;;) {
        if (!untilEos && (g_stopRec.load() || ++iters > 64)) return true;
        AMediaCodecBufferInfo info = {};
        ssize_t o = AMediaCodec_dequeueOutputBuffer(codec, &info, untilEos ? 100000 : 0);
        if (o == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
            if (untilEos && ++waits < 30) continue;
            return true;
        }
        if (o == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            if (seg.fmt) AMediaFormat_delete(seg.fmt);
            seg.fmt = AMediaCodec_getOutputFormat(codec);
            continue;
        }
        if (o == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            continue;
        }
        if (o < 0) {
            printf("encoder output error %zd for %s — recreating encoder\n", o, camName.c_str());
            return false;
        }
        size_t sz = 0;
        uint8_t* buf = AMediaCodec_getOutputBuffer(codec, o, &sz);
        bool eos = (info.flags & 4 /*END_OF_STREAM*/) != 0;
        if (buf && info.size > 0 && seg.fmt && !(info.flags & 2 /*CODEC_CONFIG*/)) {
            seg.sample(buf + info.offset, &info, g_cfg.segSec);
        }
        AMediaCodec_releaseOutputBuffer(codec, o, false);
        if (eos) return true;
    }
}

struct EncoderHandle {
    AMediaCodec* codec = nullptr;
    int stride = 0;
    int slice = 0;
};

static EncoderHandle createEncoder(int encW, int encH, const std::string& camName) {
    EncoderHandle eh;
    eh.stride = encW;
    eh.slice = encH;
    AMediaCodec* codec = AMediaCodec_createEncoderByType("video/avc");
    if (!codec) {
        printf("createEncoderByType failed for %s\n", camName.c_str());
        return eh;
    }
    AMediaFormat* f = AMediaFormat_new();
    AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, "video/avc");
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, encW);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, encH);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_BIT_RATE, g_cfg.bitrate);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_FRAME_RATE, g_cfg.fps);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_I_FRAME_INTERVAL, 1);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_COLOR_FORMAT, 21 /*YUV420SemiPlanar*/);
    media_status_t ms = AMediaCodec_configure(codec, f, nullptr, nullptr, AMEDIACODEC_CONFIGURE_FLAG_ENCODE);
    AMediaFormat_delete(f);
    if (ms != AMEDIA_OK || AMediaCodec_start(codec) != AMEDIA_OK) {
        printf("encoder configure/start failed (%d) for %s\n", (int)ms, camName.c_str());
        AMediaCodec_delete(codec);
        return eh;
    }
    AMediaFormat* inf = AMediaCodec_getInputFormat(codec);
    int32_t v = 0;
    if (inf && AMediaFormat_getInt32(inf, "stride", &v) && v >= encW) eh.stride = v;
    if (inf && AMediaFormat_getInt32(inf, "slice-height", &v) && v >= encH) eh.slice = v;
    if (inf) AMediaFormat_delete(inf);
    eh.codec = codec;
    return eh;
}

static void destroyEncoder(EncoderHandle& eh, Segmenter& seg, bool flushEos, const std::string& camName) {
    if (eh.codec) {
        if (flushEos) {
            ssize_t ib = AMediaCodec_dequeueInputBuffer(eh.codec, 150000);
            if (ib >= 0) {
                AMediaCodec_queueInputBuffer(eh.codec, ib, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                drainEncoder(eh.codec, seg, true, camName);
            }
        }
        seg.close();
        AMediaCodec_stop(eh.codec);
        AMediaCodec_delete(eh.codec);
        eh.codec = nullptr;
    } else {
        seg.close();
    }
    if (seg.fmt) {
        AMediaFormat_delete(seg.fmt);
        seg.fmt = nullptr;
    }
}

static void recordCam(CamCfg cam, const sc::Input in) {
    const int srcW = in.res[0].width, srcH = in.res[0].height, srcStride = srcW * 2;
    // Encode at 2/3 size (1920x1300 -> 1280x864) to keep four cameras light on the CPU.
    const int encW = (srcW * 2 / 3) & ~15, encH = ((srcH * 2 / 3)) & ~15;
    std::string dir = g_cfg.root + "/loop/" + g_cfg.trip + "/" + cam.name;
    if (!g_cfg.liveOnly) mkdirs(dir);
    mkdirs(g_cfg.root + "/live");
    const std::string photoDir = g_cfg.root + "/photos/raw";
    mkdirs(photoDir);
    int photoSeen = g_photoGen.load();
    const std::string previewPath = g_cfg.root + "/live/" + cam.name + ".bmp";

    auto open_ = (sc::OpenFn)dlsym(g_lib, "qcarcam_open");
    auto sbuf = (sc::SBuffersFn)dlsym(g_lib, "qcarcam_s_buffers");
    auto start = (sc::HndlFn)dlsym(g_lib, "qcarcam_start");
    auto stop = (sc::HndlFn)dlsym(g_lib, "qcarcam_stop");
    auto close_ = (sc::HndlFn)dlsym(g_lib, "qcarcam_close");
    auto getf = (sc::GetFrameFn)dlsym(g_lib, "qcarcam_get_frame");
    auto rel = (sc::ReleaseFn)dlsym(g_lib, "qcarcam_release_frame");

    const int NBUF = 4;
    size_t bytes = (size_t)srcStride * srcH;
    int ionFd = open("/dev/ion", O_RDONLY);
    std::vector<int> fds(NBUF, -1);
    std::vector<uint8_t*> maps(NBUF, nullptr);
    sc::Buffer bufs[NBUF] = {};
    bool ionOk = ionFd >= 0;
    uint32_t heaps[] = {1u << 25, 1u << 0, 1u << 21};
    uint32_t heapUsed = 0;
    if (ionOk) {
        for (uint32_t hm : heaps) {
            int fd = ionAlloc(ionFd, bytes, hm);
            if (fd >= 0) { close(fd); heapUsed = hm; break; }
        }
        if (!heapUsed) ionOk = false;
    }
    for (int i = 0; ionOk && i < NBUF; i++) {
        fds[i] = ionAlloc(ionFd, bytes, heapUsed);
        if (fds[i] < 0) { ionOk = false; break; }
        maps[i] = (uint8_t*)mmap(nullptr, bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fds[i], 0);
        if (maps[i] == MAP_FAILED) { ionOk = false; break; }
        bufs[i].nPlanes = 1;
        bufs[i].planes[0] = {(uint32_t)srcW, (uint32_t)srcH, (uint32_t)srcStride, (uint32_t)bytes, (void*)(intptr_t)fds[i]};
    }
    if (!ionOk) {
        setError("buffer alloc failed for " + cam.name);
        for (int i = 0; i < NBUF; i++) { if (maps[i] && maps[i] != MAP_FAILED) munmap(maps[i], bytes); if (fds[i] >= 0) close(fds[i]); }
        if (ionFd >= 0) close(ionFd);
        return;
    }

    sc::Buffers b = {sc::FMT_UYVY8, bufs, NBUF, sc::BUF_OS_HNDL | sc::BUF_CACHE};
    std::vector<uint8_t> previewBuf, liveBuf;
    const int64_t periodNs = 1000000000LL / std::max(1, g_cfg.fps);
    int backoffMs = 1000;
    std::atomic<long long>& frameCount = g_frames.find(cam.name)->second;   // entry created before threads start
    auto liveIt = g_live.find(cam.name);
    LiveSlot* live = liveIt != g_live.end() ? liveIt->second.get() : nullptr;
    // Retry limits: reopening a camera over and over could disturb BYD's own 360°/reverse view, which shares the
    // camera service, so a camera that keeps failing is left alone (with an error shown) instead of retried forever.
    int openFails = 0;
    std::vector<int64_t> stallReopens;          // monotonic times of stall reopens in the last 5 minutes
    const int MAX_OPEN_FAILS = 6, MAX_STALL_REOPENS = 3;
    const int64_t STALL_WINDOW_NS = 300LL * 1000000000LL;

    // Outer recovery loop: transparently recovers from MediaCodec errors (e.g. -38 after sleep) or QCarCam stalls.
    while (!g_stopRec.load()) {
        void* h = nullptr;
        bool started = false;
        {
            std::lock_guard<std::mutex> l(g_lock);
            h = open_(cam.id);
            if (h && sbuf(h, &b) == 0 && start(h) == 0) {
                started = true;
            } else {
                if (h) close_(h);
                h = nullptr;
                g_lastError = "camera " + cam.name + " would not start";
            }
        }
        if (!started) {
            if (++openFails >= MAX_OPEN_FAILS) {
                printf("camera %s failed to open %d times; giving up on it\n", cam.name.c_str(), openFails);
                setError("camera " + cam.name + " unavailable (gave up after " + std::to_string(openFails) + " tries)");
                break;
            }
            printf("camera %s open/start failed; retrying in %d ms\n", cam.name.c_str(), backoffMs);
            sleepInterruptibleMs(backoffMs);
            backoffMs = std::min(backoffMs * 2, 10000);
            continue;
        }

        Segmenter seg;
        seg.dir = dir;
        EncoderHandle eh = {};
        if (!g_cfg.liveOnly) eh = createEncoder(encW, encH, cam.name);
        if (!g_cfg.liveOnly && !eh.codec) {
            setError("encoder failed for " + cam.name);
            { std::lock_guard<std::mutex> l(g_lock); stop(h); close_(h); }
            sleepInterruptibleMs(backoffMs);
            backoffMs = std::min(backoffMs * 2, 10000);
            continue;
        }

        backoffMs = 1000;
        openFails = 0;
        clearErrorIf("camera " + cam.name);
        clearErrorIf("encoder failed for " + cam.name);
        clearErrorIf("no video from " + cam.name);

        int64_t nextTs = 0, ptsBaseNs = -1, lastPtsUs = -1, nextPrev = 0, nextLive = 0;
        int camMisses = 0;
        int codecInStalls = 0;
        bool codecHealthy = true;
        bool stalled = false;

        while (!g_stopRec.load()) {
            sc::FrameInfo fi = {};
            int r = getf(h, &fi, 500000000ull, 0);
            if (r != 0) {
                if (++camMisses == 6) setError("no video from " + cam.name);
                if (camMisses >= 20) {
                    // Camera stream stopped delivering frames for ~10 s (e.g. QNX sleep/wake); reopen stream cleanly.
                    printf("camera %s stalled (%d misses) — reopening stream\n", cam.name.c_str(), camMisses);
                    stalled = true;
                    break;
                }
                continue;
            }
            if (camMisses >= 6) clearErrorIf("no video from " + cam.name);
            camMisses = 0;
            if (fi.idx < 0 || fi.idx >= NBUF) continue;

            const int64_t nowNs = monoNs();
            bool wantPreview = (nowNs >= nextPrev);
            if (wantPreview) {
                nextPrev = nowNs + 1000000000LL;
                buildPreviewBmp(previewBuf, maps[fi.idx], srcW, srcH, srcStride);
            }
            int liveW = 0, liveH = 0;
            bool wantLive = live && live->clients.load() > 0 && nowNs >= nextLive;
            if (wantLive) {
                // Minimum gap of 3/4 of the frame period: camera frames arrive on their own clock (~30 fps), and an
                // exact 66.7 ms gate would miss every other slot by a hair and settle near 10 fps instead of 15.
                nextLive = nowNs + (1000000000LL / LIVE_FPS) * 3 / 4;
                buildLiveRgb565(liveBuf, liveW, liveH, maps[fi.idx], srcW, srcH, srcStride);
            }

            if (g_cfg.liveOnly) frameCount++;
            if (!g_cfg.liveOnly && nowNs >= nextTs) {
                nextTs = (nextTs == 0 ? nowNs : nextTs) + periodNs;
                if (nextTs < nowNs) nextTs = nowNs + periodNs;

                ssize_t ib = AMediaCodec_dequeueInputBuffer(eh.codec, 20000);
                if (ib >= 0) {
                    codecInStalls = 0;
                    size_t isz = 0;
                    uint8_t* dst = AMediaCodec_getInputBuffer(eh.codec, ib, &isz);
                    size_t need = (size_t)eh.stride * eh.slice * 3 / 2;
                    if (dst && isz >= need) {
                        const uint8_t* src = maps[fi.idx];
                        uint8_t* yp = dst;
                        uint8_t* uvp = dst + (size_t)eh.stride * eh.slice;
                        for (int y = 0; y < encH; y++) {
                            const uint8_t* srow = src + (size_t)((y * 3) / 2) * srcStride;
                            uint8_t* drow = yp + (size_t)y * eh.stride;
                            for (int x = 0; x < encW; x++) drow[x] = srow[((x * 3) / 2) * 2 + 1];
                            if ((y & 1) == 0) {
                                uint8_t* crow = uvp + (size_t)(y / 2) * eh.stride;
                                for (int x = 0; x < encW; x += 2) {
                                    int sx = ((x * 3) / 2) & ~1;
                                    crow[x] = srow[sx * 2];
                                    crow[x + 1] = srow[sx * 2 + 2];
                                }
                            }
                        }
                        if (ptsBaseNs < 0) ptsBaseNs = nowNs;
                        int64_t ptsUs = (nowNs - ptsBaseNs) / 1000;
                        if (ptsUs <= lastPtsUs) ptsUs = lastPtsUs + 1;
                        lastPtsUs = ptsUs;
                        media_status_t qst = AMediaCodec_queueInputBuffer(eh.codec, ib, 0, need, ptsUs, 0);
                        if (qst != AMEDIA_OK) {
                            printf("encoder queueInputBuffer error %d for %s\n", (int)qst, cam.name.c_str());
                            codecHealthy = false;
                        } else {
                            frameCount++;
                        }
                    } else {
                        AMediaCodec_queueInputBuffer(eh.codec, ib, 0, 0, 0, 0);
                    }
                } else if (ib == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
                    if (++codecInStalls >= g_cfg.fps * 5) {
                        printf("encoder input stalled for %s — recreating encoder\n", cam.name.c_str());
                        codecHealthy = false;
                    }
                } else {
                    printf("encoder input error %zd for %s — recreating encoder\n", ib, cam.name.c_str());
                    codecHealthy = false;
                }
            }

            // Photo request: one full-size frame, written under a .part name and renamed so the app never reads half a file.
            if (g_photoGen.load() != photoSeen) {
                photoSeen = g_photoGen.load();
                const std::string fin = photoDir + "/" + stamp() + "_" + cam.name + ".bmp";
                writeBmpFromUyvy((fin + ".part").c_str(), maps[fi.idx], srcW, srcH, srcStride);
                rename((fin + ".part").c_str(), fin.c_str());
            }

            // Release the QCarCam frame IMMEDIATELY before doing any disk I/O or muxer/encoder draining.
            rel(h, fi.idx);

            if (wantLive) {
                {
                    std::lock_guard<std::mutex> l(live->m);
                    live->frame.swap(liveBuf);
                    live->w = liveW; live->h = liveH;
                    live->seq++;
                }
                live->cv.notify_all();
            }
            if (wantPreview) flushPreviewBmp(previewPath, previewBuf);

            if (!g_cfg.liveOnly && codecHealthy && !drainEncoder(eh.codec, seg, false, cam.name)) {
                codecHealthy = false;
            }

            if (!codecHealthy) {
                setError("encoder reset on " + cam.name);
                destroyEncoder(eh, seg, false, cam.name);
                sleepInterruptibleMs(1000);
                if (g_stopRec.load()) break;
                eh = createEncoder(encW, encH, cam.name);
                if (!eh.codec) {
                    // Fall back to full camera + encoder recovery
                    break;
                }
                ptsBaseNs = -1;
                lastPtsUs = -1;
                codecInStalls = 0;
                codecHealthy = true;
                clearErrorIf("encoder reset on " + cam.name);
            }
        }

        destroyEncoder(eh, seg, codecHealthy, cam.name);
        {
            std::lock_guard<std::mutex> l(g_lock);
            stop(h);
            close_(h);
        }
        if (stalled) {
            const int64_t now = monoNs();
            stallReopens.erase(std::remove_if(stallReopens.begin(), stallReopens.end(),
                [&](int64_t t) { return now - t > STALL_WINDOW_NS; }), stallReopens.end());
            stallReopens.push_back(now);
            if ((int)stallReopens.size() > MAX_STALL_REOPENS) {
                printf("camera %s stalled %zu times in 5 min; giving up on it\n", cam.name.c_str(), stallReopens.size());
                setError("no video from " + cam.name + " (gave up after repeated stalls)");
                break;
            }
        }
        if (!g_stopRec.load()) {
            sleepInterruptibleMs(1500);
        }
    }

    for (int i = 0; i < NBUF; i++) {
        if (maps[i] && maps[i] != MAP_FAILED) munmap(maps[i], bytes);
        if (fds[i] >= 0) close(fds[i]);
    }
    close(ionFd);
    g_camThreadsDone++;
}

static int cmdRecord(int argc, char** argv) {
    // argv: record root segSec fps kbps maxMB id:name...   or   live root id:name...
    if (g_cfg.liveOnly) {
        if (argc < 4) { printf("usage: sc live <root> <id:name>...\n"); return 1; }
        // Shift into the record layout: root at [2], cameras from [7].
        static std::vector<char*> a;
        a = {argv[0], argv[1], argv[2], (char*)"60", (char*)"15", (char*)"0", (char*)"0"};
        for (int i = 3; i < argc; i++) a.push_back(argv[i]);
        argc = (int)a.size(); argv = a.data();
    }
    if (argc < 8) { printf("usage: sc record <root> <segSec> <fps> <kbps> <maxLoopMB> <id:name>...\n"); return 1; }
    g_cfg.root = argv[2]; g_cfg.segSec = atoi(argv[3]); g_cfg.fps = atoi(argv[4]);
    g_cfg.bitrate = atoi(argv[5]) * 1000; g_cfg.maxLoopBytes = atoll(argv[6]) << 20;
    g_cfg.trip = stamp();
    std::vector<CamCfg> cams;
    for (int i = 7; i < argc; i++) {
        std::string a = argv[i]; size_t c = a.find(':');
        if (c == std::string::npos) continue;
        cams.push_back({(uint32_t)atoi(a.substr(0, c).c_str()), a.substr(c + 1)});
    }
    // Pre-populate all map entries BEFORE starting threads so g_frames structure is never mutated concurrently.
    for (auto& cam : cams) { g_frames[cam.name] = 0; g_live[cam.name] = std::make_unique<LiveSlot>(); }

    if (!g_cfg.liveOnly) {
        mkdirs(g_cfg.root + "/loop");
        cleanPartial();
    }
    signal(SIGTERM, onStopSignal); signal(SIGINT, onStopSignal); signal(SIGHUP, onStopSignal); signal(SIGUSR1, onRotateSignal);
    signal(SIGUSR2, onPhotoSignal);
    signal(SIGPIPE, SIG_IGN);
    // Live view: SC_LIVE="<port>:<token>" (environment, so the token never appears in the process list).
    if (const char* lv = getenv("SC_LIVE")) {
        std::string s = lv; size_t c = s.find(':');
        if (c != std::string::npos && c + 1 < s.size()) {
            g_liveToken = s.substr(c + 1);
            int port = atoi(s.substr(0, c).c_str());
            if (!startLiveServer(port)) printf("live view: cannot listen on port %d (%s)\n", port, strerror(errno));
            else printf("live view on 127.0.0.1:%d\n", port);
        }
    }
    if (!initAis()) return 1;
    auto query = (sc::QueryFn)dlsym(g_lib, "qcarcam_query_inputs");
    static sc::Input inputs[16];
    unsigned n = 0;
    query(inputs, 16, &n);
    std::vector<std::thread> threads;
    for (auto& cam : cams) {
        const sc::Input* in = nullptr;
        for (unsigned i = 0; i < n && i < 16; i++) if (inputs[i].desc == cam.id) in = &inputs[i];
        if (!in || !in->numRes) { setError("camera " + cam.name + " not available"); continue; }
        threads.emplace_back(recordCam, cam, *in);
    }
    printf("recording trip %s (v%d) with %zu cameras\n", g_cfg.trip.c_str(), sc::HELPER_VERSION, threads.size());
    // Dash cam records while driving only. If the head unit has been suspended (the car was switched off), stop.
    const int64_t sleepGap0 = bootNs() - monoNs();
    bool slept = false;
    int64_t lastViewerNs = monoNs();
    while (!g_stopRec.load()) {
        if (g_cfg.liveOnly) {
            // Live-only: close the cameras once nobody has watched for 20 s (e.g. the app was closed or killed).
            bool watched = false;
            for (auto& kv : g_live) if (kv.second->clients.load() > 0) watched = true;
            if (watched) lastViewerNs = monoNs();
            else if (monoNs() - lastViewerNs > 20LL * 1000000000LL) {
                printf("live view: no viewers for 20 s; stopping\n");
                g_stopRec = true;
                break;
            }
        }
        if ((bootNs() - monoNs()) - sleepGap0 > 15LL * 1000000000LL) {
            printf("head unit was asleep; stopping (dash cam only records while the car is on)\n");
            setError("stopped: the car was switched off");
            slept = true;
            g_stopRec = true;
            break;
        }
        writeStatus(cams, true);
        sleep(1);
    }
    for (auto& kv : g_live) kv.second->cv.notify_all();
    if (g_liveFd >= 0) { shutdown(g_liveFd, SHUT_RDWR); close(g_liveFd); g_liveFd = -1; }
    // Wait up to 8 s for the cameras to finish their last clips. If a vendor call hangs, record that we stopped and
    // exit anyway; the camera service releases a dead client's streams.
    const int64_t deadline = monoNs() + 8LL * 1000000000LL;
    while (g_camThreadsDone.load() < (int)threads.size() && monoNs() < deadline) usleep(50000);
    bool clean = g_camThreadsDone.load() >= (int)threads.size();
    if (!clean) {
        printf("shutdown timed out; exiting without waiting for the cameras\n");
        setError("recorder stopped (camera shutdown timed out)");
        writeStatus(cams, false);
        _exit(3);
    }
    for (auto& t : threads) t.join();
    writeStatus(cams, false);
    cleanup();
    printf("stopped%s\n", slept ? " after sleep" : "");
    _exit(0);   // detached live-view threads may still be finishing a send; skip static destructors
}

int main(int argc, char** argv) {
    setvbuf(stdout, nullptr, _IONBF, 0);
    if (argc >= 2 && !strcmp(argv[1], "version")) { printf("%d\n", sc::HELPER_VERSION); return 0; }
    if (argc >= 2 && !strcmp(argv[1], "record")) return cmdRecord(argc, argv);
    if (argc >= 2 && !strcmp(argv[1], "live")) { g_cfg.liveOnly = true; return cmdRecord(argc, argv); }
    signal(SIGALRM, onSignal); signal(SIGTERM, onSignal); signal(SIGINT, onSignal); signal(SIGHUP, onSignal);
    if (argc >= 2 && !strcmp(argv[1], "list")) return cmdList();
    if (argc >= 4 && !strcmp(argv[1], "snap")) return cmdSnap((uint32_t)atoi(argv[2]), argv[3]);
    printf("usage: sc version | sc list | sc snap <inputId> <out.bmp> | sc record ...\n");
    return 1;
}
