// Text generation on one loaded llama.cpp model, without any JNI, so it can also be
// built and checked on a desktop (hosttest/).
#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "llama.h"

struct mtmd_context;

namespace vo {

/**
 * One loaded model with its context.
 *
 * Every page the forensic pass reads starts with the same governing text (Constitution,
 * method, rules): about nine tenths of the prompt. The model's memory of that text is kept
 * and reused, so each call reads only what is new. Nothing else survives a call: the source
 * text and the answer of one call are removed before the next, so one sealed window can
 * never colour another.
 */
class Session {
public:
    /**
     * [keepPath] is where the memory of the governing text is saved, so that a phone reads it
     * once and not again for every report. Empty: it is kept only while the app runs. The
     * files hold the governing text alone, never a page or an answer.
     */
    static Session * load(const std::string & path, int32_t nCtx, int32_t nGpuLayers, std::string & error,
                          const std::string & keepPath = "");
    ~Session();

    Session(const Session &) = delete;
    Session & operator=(const Session &) = delete;

    /**
     * Greedy completion of [prompt]. [cuts] are byte offsets in [prompt] at which a stretch
     * of governing text ends that later calls will repeat word for word. The memory up to each
     * cut is kept. Returns false, with a reason in [out], if nothing could be generated.
     */
    bool generate(const std::string & prompt, const std::vector<size_t> & cuts, int32_t maxTokens, std::string & out);

    /**
     * A filled-in form: [begin] reads the prompt as [generate] does; then [add] puts fixed words in
     * the answer, [write] lets the model write up to a closing quotation mark (or [maxTokens], shown by "…"), and [choose] has it pick
     * one of [options], which is then added whole. So an answer always has its shape, and where the
     * options are the sentences of a page the model can only quote what stands there. Fixed words are
     * read and not written, which is several times faster. Each returns false when nothing more can come.
     */
    bool begin(const std::string & prompt, const std::vector<size_t> & cuts, int32_t maxTokens, std::string & error);
    bool add(const std::string & text);
    bool write(int32_t maxTokens, std::string & out);
    /** The number of the option, or -1. */
    int32_t choose(const std::vector<std::string> & options);

    /**
     * Pictures. [openPictures] loads the part of the model that sees ([path], its own file) and
     * [closePictures] frees it. [look] reads a picture ([rgb]: three bytes a point, row by row) and the
     * question after it; then [write] and [choose] take the answer, as in a form. Nothing of a picture is
     * left for the next call, and the kept governing text is read back from its file when it is needed.
     */
    bool openPictures(const std::string & path, std::string & error);
    void closePictures();
    bool look(const uint8_t * rgb, uint32_t width, uint32_t height, const std::string & question, int32_t maxTokens, std::string & error);

    /** Ends the running call, and every later one, until it is set back to false. */
    void stop(bool value) { stopped_.store(value); }
    bool stopped() const { return stopped_.load(); }

    // Read from another thread while generate() runs.
    std::atomic<int32_t> promptTokensRead{0};
    std::atomic<int32_t> promptTokensTotal{0};
    std::atomic<int32_t> tokensWritten{0};
    /** Where the governing text ends in the running prompt, in tokens. */
    std::atomic<int32_t> promptTokensKept{0};
    // Since the model was loaded.
    std::atomic<int32_t> millisOnGoverningText{0};
    std::atomic<int32_t> allRead{0}, allReadMillis{0}, allWritten{0}, allWrittenMillis{0};

private:
    struct Checkpoint {
        size_t tokens;  // the first [tokens] tokens of kept_ are in memory
        // The part of the memory that cannot be rolled back: 100 MB and more, so it is shared, never copied.
        std::shared_ptr<const std::vector<uint8_t>> state;
    };

    Session() = default;
    void openSaved(const std::string & keepPath);
    void save();
    std::string applyChatTemplate(const std::string & prompt, size_t & promptAt) const;
    std::vector<llama_token> tokenize(const std::string & text, bool start = true) const;
    bool feed(std::vector<llama_token> tokens, bool written);
    llama_token best() const;
    std::string piece(llama_token token) const;
    bool decode(std::vector<llama_token> & tokens, size_t from, size_t to);
    size_t restore(const std::vector<llama_token> & tokens);
    void forget();
    static size_t common(const std::vector<llama_token> & a, const std::vector<llama_token> & b);

    llama_model * model_ = nullptr;
    llama_context * ctx_ = nullptr;
    const llama_vocab * vocab_ = nullptr;
    mtmd_context * pictures_ = nullptr;
    const char * chatTemplate_ = nullptr;  // owned by the model
    std::vector<llama_token> kept_;
    std::vector<Checkpoint> checkpoints_;
    std::string keepPath_;
    std::vector<llama_token> saved_;  // the text whose memory is on disk
    std::vector<Checkpoint> savedCheckpoints_;
    std::atomic<bool> stopped_{false};
    int32_t used_ = 0;      // tokens in memory during a form
    bool filling_ = false;  // a form was begun and nothing has failed since
};

} // namespace vo
