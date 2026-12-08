// Replays a multi-turn chat through the app's engine core exactly like the app does
// (static system prompt, per-turn context note inside the user message, raw assistant
// text stored with the no-think prefix) and prints latency per turn.
//
//   bench <model.gguf> <n_ctx> <threads> <script.txt> [max_tokens]
// script.txt: first block = system prompt, then blocks "### user" separated, "### note" optional.
#include <chrono>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>
#include "engine_core.h"

int main(int argc, char **argv) {
    if (argc < 5) { fprintf(stderr, "usage: bench model n_ctx threads script [max_tokens]\n"); return 2; }
    velvet::init_backend("");
    velvet::Engine e;
    auto t0 = std::chrono::steady_clock::now();
    if (!e.load(argv[1], atoi(argv[2]), atoi(argv[3]), false)) { fprintf(stderr, "load failed\n"); return 1; }
    printf("load: %.1f s | %s\n", std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(), velvet::system_info());

    std::ifstream in(argv[4]);
    std::stringstream ss; ss << in.rdbuf();
    std::string all = ss.str();
    std::vector<std::string> blocks;
    size_t pos = 0;
    while (true) {
        size_t next = all.find("\n### user\n", pos);
        blocks.push_back(all.substr(pos, next == std::string::npos ? std::string::npos : next - pos));
        if (next == std::string::npos) break;
        pos = next + 10;
    }
    velvet::SamplingParams sp;
    sp.max_tokens = argc > 5 ? atoi(argv[5]) : 160;
    std::vector<std::pair<std::string, std::string>> msgs = {{"system", blocks[0]}};
    printf("system prompt tokens: %d\n\n", e.token_count(blocks[0]));
    for (size_t i = 1; i < blocks.size(); ++i) {
        // Same split as the app: everything before the newest message is "stable" (checkpointed).
        std::string stable = e.apply_template(msgs, false);
        msgs.push_back({"user", blocks[i]});
        std::string prompt = e.apply_template(msgs, true);
        std::string tail = prompt;
        if (prompt.compare(0, stable.size(), stable) == 0) tail = prompt.substr(stable.size()); else stable.clear();
        std::string reply;
        auto g0 = std::chrono::steady_clock::now();
        int n = e.generate(stable, tail, sp, [&](const std::string &t) { reply += t; return true; });
        double total = std::chrono::duration<double>(std::chrono::steady_clock::now() - g0).count();
        const auto &s = e.stats();
        printf("TURN %zu | prompt %d tok, reused %d (%.0f%%), new %d | prefill %.1f s | first token %.1f s | "
               "gen %d tok @ %.1f tok/s | total %.1f s%s\n",
               i, s.prompt_tokens, s.reused_tokens, 100.0 * s.reused_tokens / std::max(1, s.prompt_tokens),
               s.prompt_tokens - s.reused_tokens, s.prompt_ms / 1000, s.first_token_ms / 1000, n, s.gen_tps, total, s.from_checkpoint ? " (checkpoint)" : "");
        std::string one = reply;
        for (auto &ch : one) if (ch == '\n') ch = ' ';
        std::string u = blocks[i].substr(blocks[i].rfind('\n') == std::string::npos ? 0 : blocks[i].rfind('\n') + 1);
        printf("  user: %.100s\n  reply: %s\n\n", u.c_str(), one.c_str());
        fflush(stdout);
        msgs.push_back({"assistant", e.assistant_prefix() + reply});
    }
    return 0;
}
