// Sayo Button — Geode v6 mod for Geometry Dash 2.2091 (Android)
//
// The Sayo Bridge app reads the HC-05 and sends one byte per event to
// 127.0.0.1:<port> over UDP:
//   'D' = button pressed   'U' = button released   'H' = button connected
// This mod receives those bytes and presses/releases jump directly in the game,
// so there is no fake screen tap in between.

#include <Geode/Geode.hpp>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include <atomic>
#include <thread>

using namespace geode::prelude;

namespace {

std::atomic<bool> g_running{true};
bool g_held = false; // only touched on the main thread

// The layer that should receive the input, or nullptr when not playing.
GJBaseGameLayer* playingLayer() {
    if (auto pl = PlayLayer::get()) {
        if (pl->m_isPaused || pl->m_hasCompletedLevel) return nullptr;
        return pl;
    }
    if (auto ed = LevelEditorLayer::get()) {
        if (ed->m_playbackMode == PlaybackMode::Playing) return ed;
    }
    return nullptr;
}

void applyButton(bool down) {
    if (down == g_held) return;
    g_held = down;

    if (down) {
        if (auto layer = playingLayer()) {
            layer->handleButton(true, 1, true);
        }
    } else {
        // Always deliver the release, even when paused, so jump never gets stuck.
        GJBaseGameLayer* layer = PlayLayer::get();
        if (!layer) layer = LevelEditorLayer::get();
        if (layer) layer->handleButton(false, 1, true);
    }
}

void announceConnected() {
    if (!Mod::get()->getSettingValue<bool>("show-notifications")) return;
    Notification::create("Sayo button connected", NotificationIcon::Success)->show();
}

void listenerThread(int port) {
    int sock = socket(AF_INET, SOCK_DGRAM, 0);
    if (sock < 0) {
        log::error("Sayo Button: could not create socket");
        return;
    }

    int reuse = 1;
    setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

    // Wake up regularly so the thread can stop when the game closes.
    timeval tv{};
    tv.tv_sec = 0;
    tv.tv_usec = 500 * 1000;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(static_cast<uint16_t>(port));
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);

    if (bind(sock, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0) {
        log::error("Sayo Button: could not listen on port {}", port);
        close(sock);
        return;
    }
    log::info("Sayo Button: listening on 127.0.0.1:{}", port);

    char buf[64];
    while (g_running.load()) {
        ssize_t n = recv(sock, buf, sizeof(buf), 0);
        if (n <= 0) continue;

        for (ssize_t i = 0; i < n; ++i) {
            switch (buf[i]) {
                case 'D': queueInMainThread([] { applyButton(true); }); break;
                case 'U': queueInMainThread([] { applyButton(false); }); break;
                case 'H': queueInMainThread([] { announceConnected(); }); break;
                default: break;
            }
        }
    }
    close(sock);
}

} // namespace

$on_mod(Loaded) {
    auto port = static_cast<int>(Mod::get()->getSettingValue<int64_t>("port"));
    std::thread(listenerThread, port).detach();
}
