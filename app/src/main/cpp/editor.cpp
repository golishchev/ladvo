#include <llama.h>
#include <ggml-cpu.h>
#include <thread>
#include <algorithm>
#include <chrono>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;

namespace {
void initialize() {
    static const bool ready = [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        return true;
    }();
    (void)ready;
}

// One model per active session. Never reuse the previous turn's text or KV cache.
class Editor {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model{nullptr, llama_model_free};
    std::unique_ptr<ggml_threadpool, decltype(&ggml_threadpool_free)> threads{nullptr, ggml_threadpool_free};
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx{nullptr, llama_free};
    Clock::time_point limit;
public:
    explicit Editor(const char * path) {
        initialize();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.use_mmap = true;
        model.reset(llama_model_load_from_file(path, mp));
        if (!model) throw std::runtime_error("Model unavailable");
        auto cp = llama_context_default_params();
        cp.n_ctx = 1536;
        // Leave headroom for audio capture, the IME and the app being dictated into.
        cp.n_threads = cp.n_threads_batch = std::clamp(std::thread::hardware_concurrency()/2, 1u, 4u);
        auto pool = ggml_threadpool_params_default(cp.n_threads);
        pool.poll = 0;
        threads.reset(ggml_threadpool_new(&pool));
        if (!threads) throw std::runtime_error("Cannot prepare threads");
        cp.n_batch = 512;
        cp.n_ubatch = 256;
        ctx.reset(llama_init_from_model(model.get(), cp));
        if (!ctx) throw std::runtime_error("Cannot initialize decoder");
        llama_attach_threadpool(ctx.get(), threads.get(), nullptr);
        llama_set_abort_callback(ctx.get(), [](void * p) {
            return Clock::now() > static_cast<Editor *>(p)->limit;
        }, this);
    }

    std::string run(const std::string & prompt) {
        limit = Clock::now() + std::chrono::seconds(20);
        auto c = ctx.get();
        auto vocab = llama_model_get_vocab(model.get());
        llama_memory_clear(llama_get_memory(c), true);
        std::vector<llama_token> input(1190);
        int n = llama_tokenize(vocab, prompt.data(), prompt.size(), input.data(), input.size(), false, true);
        if (n <= 0) return {};
        for (int i = 0; i < n; i += 512) {
            if (llama_decode(c, llama_batch_get_one(input.data() + i, std::min(512, n - i)))) return {};
        }
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_init_greedy(), llama_sampler_free);
        std::string out;
        for (int i = 0; i < 320; ++i) {
            auto token = llama_sampler_sample(sampler.get(), c, -1);
            if (llama_vocab_is_eog(vocab, token)) return out;
            char piece[512];
            int len = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (len <= 0 || Clock::now() > limit) return {};
            out.append(piece, len);
            if (llama_decode(c, llama_batch_get_one(&token, 1))) return {};
        }
        return {}; // A truncated edit cannot replace the spoken phrase.
    }
};
}

#ifdef __ANDROID__
#include <jni.h>
// Use byte arrays for standard UTF-8 (JNI strings use modified UTF-8).
static std::string bytes(JNIEnv * env, jbyteArray input) {
    std::string data(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, data.size(), reinterpret_cast<jbyte *>(data.data()));
    return data;
}
extern "C" JNIEXPORT jlong JNICALL
Java_app_fold_voice_QwenEditor_create(JNIEnv * env, jobject, jbyteArray path) {
    try { return reinterpret_cast<jlong>(new Editor(bytes(env, path).c_str())); }
    catch (...) { return 0; }
}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_fold_voice_QwenEditor_generate(JNIEnv * env, jobject, jlong handle, jbyteArray input) {
    try {
        auto result = reinterpret_cast<Editor *>(handle)->run(bytes(env, input));
        auto output = env->NewByteArray(result.size());
        if (output) env->SetByteArrayRegion(output, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
        return output;
    } catch (...) { return nullptr; }
}
extern "C" JNIEXPORT void JNICALL
Java_app_fold_voice_QwenEditor_destroy(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Editor *>(handle);
}
#else
#include <iostream>
int main(int argc, char ** argv) {
    if (argc != 2) return 1;
    Editor editor(argv[1]);
    std::string prompt;
    while (std::getline(std::cin, prompt, '\0')) {
        const auto start = Clock::now();
        const auto response = editor.run(prompt);
        std::cout << std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-start).count()
                  << " ms  " << response << std::endl;
    }
}
#endif
