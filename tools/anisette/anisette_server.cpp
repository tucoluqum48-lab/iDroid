// 极简 HTTP anisette 服务：GET / → JSON（X-Apple-I-MD 等），/health → OK
// 用 apple-auth 的 Client 生成 anisette 头（provision + headers）。
// 监听 127.0.0.1:6969（iDroid guest 与宿主共享 loopback）。

#include <apple_auth/client.hpp>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <thread>

static std::string json_escape(const std::string& s) {
    std::string o;
    o.reserve(s.size() + 8);
    for (char c : s) {
        switch (c) {
            case '"': o += "\\\""; break;
            case '\\': o += "\\\\"; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if ((unsigned char)c < 0x20) {
                    char b[8];
                    snprintf(b, sizeof b, "\\u%04x", (unsigned)(unsigned char)c);
                    o += b;
                } else o += c;
        }
    }
    return o;
}

static std::string headers_to_json(const apple_auth::Headers& h) {
    std::string j = "{";
    bool first = true;
    for (const auto& kv : h) {
        if (!first) j += ",";
        first = false;
        j += "\"" + json_escape(kv.first) + "\":\"" + json_escape(kv.second) + "\"";
    }
    j += "}";
    return j;
}

static void send_all(int fd, const std::string& s) {
    size_t off = 0;
    while (off < s.size()) {
        ssize_t n = ::send(fd, s.data() + off, s.size() - off, 0);
        if (n <= 0) break;
        off += (size_t)n;
    }
}

int main(int argc, char** argv) {
    std::string state_dir = argc > 1 ? argv[1] : "/data/local/tmp/anisette-state";
    int port = argc > 2 ? atoi(argv[2]) : 6969;

    apple_auth::ClientOptions opt;
    opt.device_platform = apple_auth::DevicePlatform::iphone;
    opt.iphone_device.model = "iPhone14,7";
    opt.iphone_device.ios_version = "27.2.1";
    opt.iphone_device.ios_build = "24B156";
    opt.serial_number = std::string("PJ0VXJ8NUGDZ");
    opt.headers["X-Mme-Device-Id"] = "00000000-0000702DCE1BD646";
    apple_auth::Client client(state_dir, opt);

    std::mutex mu;
    std::string last_json = "{}";
    bool provisioned = false;

    auto refresh = [&]() -> std::string {
        std::lock_guard<std::mutex> lk(mu);
        try {
            if (!provisioned) { client.provision(); provisioned = true; }
            apple_auth::Headers h = client.headers();
            last_json = headers_to_json(h);
        } catch (const std::exception& e) {
            fprintf(stderr, "refresh error: %s\n", e.what());
        }
        return last_json;
    };

    fprintf(stderr, "anisette_server: state=%s port=%d\n", state_dir.c_str(), port);
    fprintf(stderr, "provision...\n");
    refresh();
    fprintf(stderr, "first json (%zu bytes): %.200s\n", last_json.size(), last_json.c_str());

    int srv = ::socket(AF_INET, SOCK_STREAM, 0);
    if (srv < 0) { perror("socket"); return 1; }
    int one = 1;
    setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    sockaddr_in a{};
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    a.sin_port = htons((uint16_t)port);
    if (::bind(srv, (sockaddr*)&a, sizeof a) < 0) { perror("bind"); return 1; }
    if (::listen(srv, 16) < 0) { perror("listen"); return 1; }

    while (true) {
        int c = ::accept(srv, nullptr, nullptr);
        if (c < 0) continue;
        char buf[2048];
        ssize_t n = ::recv(c, buf, sizeof buf - 1, 0);
        if (n <= 0) { ::close(c); continue; }
        buf[n] = 0;
        std::string req(buf);
        std::string path = "/";
        {
            auto p = req.find(' ');
            if (p != std::string::npos) {
                auto e = req.find(' ', p + 1);
                if (e != std::string::npos) path = req.substr(p + 1, e - p - 1);
            }
        }
        std::string body;
        std::string status = "200 OK";
        if (path == "/health") {
            body = "OK";
        } else {
            body = refresh();
        }
        std::string resp = "HTTP/1.0 " + status + "\r\nContent-Type: application/json\r\nContent-Length: " +
                           std::to_string(body.size()) + "\r\nConnection: close\r\n\r\n" + body;
        {
            static unsigned long hits = 0;
            hits++;
            fprintf(stderr, "hit %lu path=%s bytes=%zu\n", hits, path.c_str(), body.size());
            fflush(stderr);
        }
        send_all(c, resp);
        ::close(c);
    }
    return 0;
}
