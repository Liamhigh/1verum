// Proves that keeping the governing text gives the same answers as reading it every time.
#include <chrono>
#include <cstdio>
#include <memory>
#include <thread>

#include "voinference_core.h"

static int failures = 0;
static void check(bool ok, const char * what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

int main(int argc, char ** argv) {
    if (argc < 2) return 2;
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    llama_backend_init();
    ggml_backend_load_all();
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    std::string error;
    auto open = [&] { return std::unique_ptr<vo::Session>(vo::Session::load(argv[1], 8192, 0, error)); };
    auto kept = open();
    if (!kept) { std::printf("%s\n", error.c_str()); return 1; }

    std::string rules, method;
    for (int i = 0; i < 180; i++) rules += "Rule " + std::to_string(i * 7919 % 1000) + " governs. ";
    for (int i = 0; i < 40; i++) method += "Method step " + std::to_string(i * 31 % 97) + ". ";
    auto prompt = [&](const std::string & m, int page) {
        std::string text = rules + m;
        for (int i = 0; i < 30; i++) text += "page " + std::to_string(page) + " word " + std::to_string(i * page % 89) + " ";
        return text;
    };
    const std::vector<size_t> cuts{rules.size(), rules.size() + method.size()};

    std::vector<std::string> prompts;
    for (int page = 1; page <= 6; page++) prompts.push_back(prompt(method, page));
    prompts.push_back(prompt("Now attack the candidate. ", 3));  // shares only the rules
    prompts.push_back(prompt(method, 2));                          // and back again
    size_t readKept = 0, readFresh = 0;
    bool same = true, varied = false;
    std::string first;
    for (size_t i = 0; i < prompts.size(); i++) {
        std::string a, b, c;
        std::vector<size_t> use = i == 6 ? std::vector<size_t>{cuts[0]} : cuts;
        const bool okA = kept->generate(prompts[i], use, 48, a);
        auto fresh = open();
        const bool okB = fresh->generate(prompts[i], use, 48, b);
        readKept += kept->promptTokensTotal;
        readFresh += fresh->promptTokensTotal;
        same = same && okA && okB && a == b;
        if (i == 0) first = a; else varied = varied || a != first;
    }
    check(same, "kept memory and a fresh model give the same answer for every page");
    check(varied, "answers depend on the page, so the comparison means something");

    // Plain use in between (chat, narrative) must not disturb it.
    std::string chat, after, fresh;
    kept->generate("Hello there, what does the seal show?", {}, 16, chat);
    kept->generate(prompts[4], cuts, 48, after);
    open()->generate(prompts[4], cuts, 48, fresh);
    check(after == fresh, "a chat in between changes nothing");

    // Time saved on the second page.
    auto timed = [&](vo::Session & s, const std::string & p) {
        std::string o;
        const auto t = std::chrono::steady_clock::now();
        s.generate(p, cuts, 1, o);
        return std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count();
    };
    auto s = open();
    const double cold = timed(*s, prompts[0]), warm = timed(*s, prompts[1]);
    std::printf("     first page %.3fs, next page %.3fs\n", cold, warm);
    check(warm < cold / 3, "a later page skips the text already read");

    // Stop, from another thread, part way through; then the model still works.
    std::string stoppedOut, again;
    std::thread stopper([&] { std::this_thread::sleep_for(std::chrono::milliseconds(30)); s->stop(true); });
    const bool finished = s->generate(prompts[2] + rules, {}, 4000, stoppedOut);
    stopper.join();
    check(!finished && stoppedOut == "stopped.", "stop ends a running call");
    s->stop(false);
    s->generate(prompts[4], cuts, 48, again);
    check(again == fresh, "after a stop the next answer is the same as from a fresh model");

    // A filled-in form: fixed words, free words and a choice, the same from kept memory as from a fresh model.
    const std::vector<std::string> options{"page 5 word 0", "page 5 word 5", "page 5 word 10 and more"};
    auto form = [&](vo::Session & one, int & picked) {
        std::string none, words;
        bool ok = one.begin(prompts[4], cuts, 64, none) && one.add("{\"title\":\"") && one.write(6, words) && one.add("\",\"quote\":\"");
        picked = ok ? one.choose(options) : -1;
        ok = ok && one.add("\"}");
        return ok ? words : std::string("failed");
    };
    int pickedKept = -1, pickedAgain = -1, pickedFresh = -1;
    const std::string formKept = form(*kept, pickedKept), formAgain = form(*kept, pickedAgain);
    const std::string formFresh = form(*open(), pickedFresh);
    check(formKept != "failed" && formKept == formAgain && formKept == formFresh, "a form is filled the same every time");
    check(pickedKept >= 0 && pickedKept == pickedAgain && pickedKept == pickedFresh, "and the same option is picked");
    kept->generate(prompts[4], cuts, 48, again);
    check(again == fresh, "an answer after a form is the same as from a fresh model");
    kept->stop(true);
    check(form(*kept, pickedKept) == "failed", "a stopped form says so");
    kept->stop(false);

    // Saved on disk: a new start of the app reads only the page.
    const std::string keep = argc > 2 ? argv[2] : "core_test.memory";
    auto forgetFile = [&] { std::remove(keep.c_str()); std::remove((keep + ".index").c_str()); };
    auto openKept = [&] { return std::unique_ptr<vo::Session>(vo::Session::load(argv[1], 24576, 0, error, keep)); };
    std::string longRules;
    while (longRules.size() < rules.size() * 8) longRules += rules;
    const std::vector<size_t> longCuts{longRules.size(), longRules.size() + method.size()};
    auto longPrompt = [&](int page) { return longRules + prompt(method, page).substr(rules.size()); };
    forgetFile();
    std::string plain, firstRun, secondRun, attack, attackPlain, third;
    std::unique_ptr<vo::Session>(vo::Session::load(argv[1], 24576, 0, error))->generate(longPrompt(3), longCuts, 48, plain);
    { auto one = openKept(); one->generate(longPrompt(3), longCuts, 48, firstRun);
      std::printf("     %d tokens, %d of them kept\n", one->promptTokensTotal.load(), one->promptTokensKept.load()); }
    auto two = openKept();
    two->generate(longPrompt(3), longCuts, 48, secondRun);
    check(!plain.empty() && plain == firstRun && plain == secondRun, "memory loaded from disk gives the same answer");
    check(two->millisOnGoverningText == 0 && two->allRead < 1000, "and the governing text is not read again");
    two->generate("Hello there.", {}, 8, chat);
    const std::string attackPrompt = longRules + "Now attack the candidate.";
    const int before = two->allRead;
    two->generate(attackPrompt, {longCuts[0]}, 24, attack);
    check(two->allRead - before < 1000, "after a chat it comes back from disk, also up to the first cut only");
    std::unique_ptr<vo::Session>(vo::Session::load(argv[1], 24576, 0, error))->generate(attackPrompt, {longCuts[0]}, 24, attackPlain);
    check(attack == attackPlain, "with the same answer");
    two->generate(longPrompt(3), longCuts, 48, third);
    check(third == plain, "and the longer text after it");

    // Stopped part way through the first reading: the next start carries on from there.
    forgetFile();
    { auto one = openKept();
      std::atomic<bool> over{false};
      std::thread halt([&] {
          while (!over && one->promptTokensRead < 4608) std::this_thread::sleep_for(std::chrono::milliseconds(1));
          one->stop(true);
      });
      std::string none; one->generate(longPrompt(3), longCuts, 48, none); over = true; halt.join(); }
    { auto one = openKept(); one->generate(longPrompt(3), longCuts, 48, third);
      check(third == plain && one->allRead + 4096 == one->promptTokensTotal, "a reading that was stopped carries on where it was saved"); }

    // A damaged file is not used.
    { FILE * f = std::fopen(keep.c_str(), "ab"); std::fputc('x', f); std::fclose(f); }
    { auto one = openKept(); one->generate(longPrompt(3), longCuts, 48, third);
      check(third == plain && one->allRead == one->promptTokensTotal, "a damaged file is read again, not used"); }
    { FILE * f = std::fopen((keep + ".index").c_str(), "rb+"); std::fseek(f, 80, SEEK_SET); std::fputc('x', f); std::fclose(f); }
    { auto one = openKept(); one->generate(longPrompt(3), longCuts, 48, third);
      check(third == plain && one->allRead == one->promptTokensTotal, "nor is a damaged index"); }
    forgetFile();
    { auto one = std::unique_ptr<vo::Session>(vo::Session::load(argv[1], 24576, 0, error, "/no/such/folder/x"));
      one->generate(longPrompt(3), longCuts, 48, third); check(third == plain, "no room to save: it still answers"); }

    // Pictures: a page with a thick black bar across it, and an empty one.
    if (argc > 3) {
        constexpr uint32_t side = 384;
        std::vector<uint8_t> empty(side * side * 3, 255), bar = empty;
        std::fill(bar.begin() + side * 150 * 3, bar.begin() + side * 230 * 3, 0);
        const std::string question = "Is there a thick black bar in this picture? Answer with one word: Yes or No.";
        std::string e, before, later;
        check(!s->look(bar.data(), side, side, question, 16, e), "without the part that sees, no picture is read");
        check(!s->openPictures("/no/such/file", e) && !e.empty(), "a missing file is refused");
        s->generate(prompts[4], cuts, 48, before);
        check(s->openPictures(argv[3], e), "the part that sees is loaded");
        auto answer = [&](const std::vector<uint8_t> & rgb) { return s->look(rgb.data(), side, side, question, 16, e) ? s->choose({"Yes", "No"}) : -1; };
        check(answer(bar) == 0 && answer(empty) == 1 && answer(bar) == 0, "the answer follows the picture, and is the same again");
        s->generate(prompts[4], cuts, 48, later);
        check(later == before && before == fresh, "an answer after a picture is the same as before it");
        s->stop(true);
        check(answer(bar) == -1 && e == "stopped.", "a stopped picture says so");
        s->stop(false);
        s->closePictures();
        check(answer(bar) == -1, "once closed, no picture is read");
    }

    std::string tooLong, longText;
    while (longText.size() < 200000) longText += rules;
    check(!s->generate(longText, {}, 4000, tooLong), "a prompt that cannot fit is refused");
    return failures == 0 ? 0 : 1;
}
