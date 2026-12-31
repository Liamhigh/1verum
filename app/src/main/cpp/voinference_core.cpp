#include "voinference_core.h"

#include <algorithm>
#include <thread>

namespace vo {

namespace {
// Below this a kept stretch saves less than the bookkeeping costs.
constexpr size_t kMinKeptTokens = 32;
}

Session * Session::load(const std::string & path, int32_t nCtx, int32_t nGpuLayers, std::string & error) {
    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = nGpuLayers;
    llama_model * model = llama_model_load_from_file(path.c_str(), modelParams);
    if (model == nullptr) {
        error = "Failed to load model: " + path;
        return nullptr;
    }

    llama_context_params ctxParams = llama_context_default_params();
    ctxParams.n_ctx = static_cast<uint32_t>(nCtx);
    // Keep the whole context available for Constitution + evidence without allocating
    // an equally large decode batch on memory-constrained Android devices.
    ctxParams.n_batch = static_cast<uint32_t>(std::min(nCtx, 512));
    // Use the performance cluster only, not every core.
    //
    // hardware_concurrency() reports all cores, and on the big.LITTLE layout every
    // Android phone uses, that mixes fast cores with slow ones. Token generation is
    // memory-bandwidth bound and runs in lockstep, so each step waits on the
    // slowest thread: adding little cores *lowers* throughput. Measured on an
    // SM-A366B (8 cores), all-8 gave ~2 tok/s — a chat reply took six minutes and
    // read to the user as a frozen app.
    //
    // Half the cores, capped at 4, targets the big cluster on the usual 4+4 and
    // 2+6 arrangements without needing to probe the specific SoC.
    const auto cores = std::max(1u, std::thread::hardware_concurrency());
    const auto nThreads = static_cast<int32_t>(std::min(4u, std::max(1u, cores / 2)));
    ctxParams.n_threads = nThreads;
    ctxParams.n_threads_batch = nThreads;

    llama_context * ctx = llama_init_from_model(model, ctxParams);
    if (ctx == nullptr) {
        error = "Failed to create context for model: " + path;
        llama_model_free(model);
        return nullptr;
    }

    auto * session = new Session();
    session->model_ = model;
    session->ctx_ = ctx;
    session->vocab_ = llama_model_get_vocab(model);
    session->chatTemplate_ = llama_model_chat_template(model, nullptr);
    // Checked inside a decode, so a stop takes effect at once and not at the next page.
    llama_set_abort_callback(ctx, [](void * self) { return static_cast<Session *>(self)->stopped(); }, session);
    return session;
}

Session::~Session() {
    if (ctx_ != nullptr) llama_free(ctx_);
    if (model_ != nullptr) llama_model_free(model_);
}

// Instruct-tuned models depend on their chat template's turn structure. Wrap the
// prompt as a single user turn through the model's embedded template; never impose a
// Gemma-specific template on LFM3 or MiniCPM5. Fall back to raw text only if the GGUF
// has no embedded template.
std::string Session::applyChatTemplate(const std::string & prompt, size_t & promptAt) const {
    promptAt = 0;
    if (chatTemplate_ == nullptr) return prompt;
    // llama.cpp knows templates by sight. If it does not know this one, a model that has the
    // ChatML turn marks as tokens of its own (LFM does) still gets proper turns; without them
    // it would never see where to stop and would write until its limit on every page.
    const char * chatTemplate = chatTemplate_;
    if (llama_chat_apply_template(chatTemplate, nullptr, 0, true, nullptr, 0) < 0) {
        llama_token marks[8];
        const std::string start = "<|im_start|>";
        const bool chatml = llama_tokenize(vocab_, start.c_str(), static_cast<int32_t>(start.size()), marks, 8, false, true) == 1;
        if (!chatml) return prompt;
        chatTemplate = "chatml";
    }
    llama_chat_message message{"user", prompt.c_str()};
    std::vector<char> buf(prompt.size() * 2 + 256);
    int32_t needed = llama_chat_apply_template(
            chatTemplate, &message, 1, /*add_ass=*/true, buf.data(), static_cast<int32_t>(buf.size()));
    if (needed > 0 && static_cast<size_t>(needed) > buf.size()) {
        buf.resize(static_cast<size_t>(needed));
        needed = llama_chat_apply_template(
                chatTemplate, &message, 1, /*add_ass=*/true, buf.data(), static_cast<int32_t>(buf.size()));
    }
    if (needed <= 0) return prompt;
    std::string text(buf.data(), static_cast<size_t>(needed));
    promptAt = text.find(prompt);  // npos if the template changed the text: then nothing is kept
    return text;
}

std::vector<llama_token> Session::tokenize(const std::string & text) const {
    // Buffer sized generously (byte count is always >= token count for UTF-8 text).
    std::vector<llama_token> tokens(text.size() + 16);
    const int32_t n = llama_tokenize(
            vocab_, text.c_str(), static_cast<int32_t>(text.size()),
            tokens.data(), static_cast<int32_t>(tokens.size()),
            /*add_special=*/true, /*parse_special=*/true);
    tokens.resize(n > 0 ? static_cast<size_t>(n) : 0);
    return tokens;
}

// llama_batch_get_one tracks positions automatically, but a single batch may not
// exceed n_batch, so long text is fed in bounded chunks.
bool Session::decode(std::vector<llama_token> & tokens, size_t from, size_t to) {
    const size_t nBatch = llama_n_batch(ctx_);
    while (from < to) {
        const size_t count = std::min(to - from, nBatch);
        if (stopped()) return false;
        if (llama_decode(ctx_, llama_batch_get_one(tokens.data() + from, static_cast<int32_t>(count))) != 0) return false;
        from += count;
        promptTokensRead.store(static_cast<int32_t>(from));
    }
    return true;
}

void Session::forget() {
    llama_memory_clear(llama_get_memory(ctx_), false);
    kept_.clear();
    checkpoints_.clear();
}

/**
 * Takes the memory back to the longest kept stretch that [tokens] begins with, and returns
 * its length. LFM models hold recurrent and sliding-window state, which cannot be cut
 * back, so that part is put back from the copy taken at the time; the rest is then cut.
 */
size_t Session::restore(const std::vector<llama_token> & tokens) {
    size_t common = 0;
    while (common < kept_.size() && common + 1 < tokens.size() && kept_[common] == tokens[common]) common++;
    while (!checkpoints_.empty() && checkpoints_.back().tokens > common) checkpoints_.pop_back();
    if (checkpoints_.empty()) {
        forget();
        return 0;
    }
    const Checkpoint & at = checkpoints_.back();
    const size_t n = at.tokens;
    const bool ok =
            llama_state_seq_set_data_ext(ctx_, at.state.data(), at.state.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == at.state.size() &&
            llama_memory_seq_rm(llama_get_memory(ctx_), 0, static_cast<llama_pos>(n), -1) &&
            llama_memory_seq_pos_max(llama_get_memory(ctx_), 0) == static_cast<llama_pos>(n) - 1;
    if (!ok) {
        forget();
        return 0;
    }
    kept_.resize(n);
    return n;
}

bool Session::generate(const std::string & prompt, const std::vector<size_t> & cuts, int32_t maxTokens, std::string & out) {
    out.clear();
    promptTokensRead.store(0);
    promptTokensTotal.store(0);
    tokensWritten.store(0);
    if (maxTokens <= 0) return true;

    size_t promptAt = 0;
    const std::string text = applyChatTemplate(prompt, promptAt);
    std::vector<llama_token> tokens = tokenize(text);
    if (tokens.empty()) {
        out = "failed to tokenize prompt.";
        return false;
    }
    if (tokens.size() + static_cast<size_t>(maxTokens) >= llama_n_ctx(ctx_)) {
        out = "prompt + requested output exceeds the model's context window.";
        return false;
    }

    // Where the kept stretches end, in tokens. A cut can fall inside a token of the whole
    // prompt, so only the tokens both readings share are kept.
    std::vector<size_t> ends;
    if (promptAt != std::string::npos) {
        for (size_t cut : cuts) {
            if (cut == 0 || cut >= prompt.size()) continue;
            const std::vector<llama_token> head = tokenize(text.substr(0, promptAt + cut));
            size_t n = 0;
            while (n < head.size() && n + 1 < tokens.size() && head[n] == tokens[n]) n++;
            if (n >= kMinKeptTokens) ends.push_back(n);
        }
        std::sort(ends.begin(), ends.end());
        ends.erase(std::unique(ends.begin(), ends.end()), ends.end());
    }

    promptTokensTotal.store(static_cast<int32_t>(tokens.size()));
    size_t at = restore(tokens);
    promptTokensRead.store(static_cast<int32_t>(at));

    // Read up to each end on its own, so the chunks, and with them the arithmetic, are the
    // same whether a stretch was read now or earlier.
    bool ok = true;
    for (size_t end : ends) {
        if (end <= at) continue;
        ok = decode(tokens, at, end);
        if (!ok) break;
        at = end;
        Checkpoint checkpoint{end, {}};
        checkpoint.state.resize(llama_state_seq_get_size_ext(ctx_, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY));
        const size_t written = llama_state_seq_get_data_ext(
                ctx_, checkpoint.state.data(), checkpoint.state.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
        if (written == checkpoint.state.size()) {
            checkpoints_.push_back(std::move(checkpoint));
            kept_.assign(tokens.begin(), tokens.begin() + static_cast<std::ptrdiff_t>(end));
        }
    }
    ok = ok && decode(tokens, at, tokens.size());

    // Greedy sampling only — deterministic, no temperature/top-k/top-p randomness
    // (Constitution.DETERMINISM_REQUIRED).
    if (ok) {
        llama_sampler * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
        char piece[256];
        for (int32_t i = 0; i < maxTokens; i++) {
            llama_token token = llama_sampler_sample(sampler, ctx_, -1);
            if (llama_vocab_is_eog(vocab_, token)) break;
            const int32_t length = llama_token_to_piece(vocab_, token, piece, sizeof(piece), /*lstrip=*/0, /*special=*/false);
            if (length > 0) out.append(piece, static_cast<size_t>(length));
            tokensWritten.store(i + 1);
            if (i + 1 == maxTokens) break;
            if (stopped() || llama_decode(ctx_, llama_batch_get_one(&token, 1)) != 0) {
                ok = false;
                break;
            }
        }
        llama_sampler_free(sampler);
    }

    if (!ok) {
        // A decode that ended early leaves the memory part-written. Never build on it.
        forget();
        out = stopped() ? "stopped." : "native generation failed.";
        return false;
    }
    return true;
}

} // namespace vo
