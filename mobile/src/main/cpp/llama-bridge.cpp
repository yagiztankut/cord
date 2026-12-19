#include <jni.h>
#include <cstdint>
#include <string>
#include <vector>
#include <atomic>
#include <thread>
#include <mutex>
#include <chrono>
#include <android/log.h>

#include "llama.h"

#define LOG_TAG "LLM_NATIVE"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if defined(NDEBUG)
static const char* BUILD_TYPE_STR = "Release";
#else
static const char* BUILD_TYPE_STR = "Debug";
#endif

static std::atomic<bool> g_cancel_requested(false);
static std::mutex g_llama_mutex;
static std::once_flag g_backend_init_flag;

struct LlamaContextWrapper {
    std::string model_path;
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    int n_ctx = 2048;
    int n_batch = 512;
    int n_ubatch = 512;
    int n_threads = 4;
    bool is_loaded = false;
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeInitModel(
    JNIEnv* env,
    jobject obj,
    jstring model_path,
    jint n_ctx,
    jint n_threads
) {
    auto t_load_start = std::chrono::high_resolution_clock::now();
    std::lock_guard<std::mutex> lock(g_llama_mutex);
    g_cancel_requested.store(false);

    std::call_once(g_backend_init_flag, []() {
        LOGI("[LLM_NATIVE] Initializing official llama_backend_init()");
        llama_backend_init();
    });

    const char* path = env->GetStringUTFChars(model_path, nullptr);
    LOGI("[LLM_NATIVE] nativeInitModel called for path: %s (n_ctx: %d, threads: %d, build: %s)",
         path, n_ctx, n_threads, BUILD_TYPE_STR);

    if (!path || strlen(path) == 0) {
        LOGE("[LLM_NATIVE] Early Return: Model path is null or empty");
        if (path) env->ReleaseStringUTFChars(model_path, path);
        return 0;
    }

    FILE* f = fopen(path, "rb");
    if (!f) {
        LOGE("[LLM_NATIVE] Early Return: Failed to open model file at %s", path);
        env->ReleaseStringUTFChars(model_path, path);
        return 0;
    }

    fseek(f, 0, SEEK_END);
    size_t file_bytes = ftell(f);
    fseek(f, 0, SEEK_SET);

    char magic[4];
    size_t read_bytes = fread(magic, 1, 4, f);
    fclose(f);

    if (read_bytes < 4 || magic[0] != 'G' || magic[1] != 'G' || magic[2] != 'U' || magic[3] != 'F') {
        LOGE("[LLM_NATIVE] Early Return: File %s is not GGUF format (Magic: %c%c%c%c)",
             path, magic[0], magic[1], magic[2], magic[3]);
        env->ReleaseStringUTFChars(model_path, path);
        return -1;
    }

    auto* wrapper = new LlamaContextWrapper();
    wrapper->model_path = path;
    wrapper->n_ctx = n_ctx;
    wrapper->n_threads = n_threads;

    try {
        llama_model_params mparams = llama_model_default_params();
        wrapper->model = llama_model_load_from_file(path, mparams);

        if (!wrapper->model) {
            LOGE("[LLM_NATIVE] Error: llama_model_load_from_file failed for path %s (OOM or incompatible format)", path);
            delete wrapper;
            env->ReleaseStringUTFChars(model_path, path);
            return 0;
        }

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = n_ctx;
        cparams.n_batch = 512;
        cparams.n_ubatch = 512;
        cparams.n_threads = n_threads;
        cparams.n_threads_batch = n_threads;

        wrapper->ctx = llama_init_from_model(wrapper->model, cparams);
        if (!wrapper->ctx) {
            LOGE("[LLM_NATIVE] Error: llama_init_from_model failed for path %s", path);
            llama_model_free(wrapper->model);
            delete wrapper;
            env->ReleaseStringUTFChars(model_path, path);
            return 0;
        }

        wrapper->vocab = llama_model_get_vocab(wrapper->model);
        if (!wrapper->vocab) {
            LOGE("[LLM_NATIVE] Error: llama_model_get_vocab returned null for path %s", path);
            llama_free(wrapper->ctx);
            llama_model_free(wrapper->model);
            delete wrapper;
            env->ReleaseStringUTFChars(model_path, path);
            return 0;
        }
    } catch (const std::exception& e) {
        LOGE("[LLM_NATIVE] Exception caught during model load: %s", e.what());
        delete wrapper;
        env->ReleaseStringUTFChars(model_path, path);
        return 0;
    } catch (...) {
        LOGE("[LLM_NATIVE] Unknown exception caught during model load");
        delete wrapper;
        env->ReleaseStringUTFChars(model_path, path);
        return 0;
    }

    wrapper->is_loaded = true;

    char meta_name[256] = {0};
    llama_model_meta_val_str(wrapper->model, "general.name", meta_name, sizeof(meta_name));

    char meta_arch[256] = {0};
    llama_model_meta_val_str(wrapper->model, "general.architecture", meta_arch, sizeof(meta_arch));

    const char* tmpl = llama_model_chat_template(wrapper->model, nullptr);
    bool has_tmpl = (tmpl && strlen(tmpl) > 0);

    size_t file_mb = file_bytes / (1024 * 1024);
    auto t_load_end = std::chrono::high_resolution_clock::now();
    auto load_dur_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_load_end - t_load_start).count();

    jlong handle = static_cast<jlong>(reinterpret_cast<uintptr_t>(wrapper));

    LOGI("[LLM_NATIVE] nativeInitModel SUCCESS: handle = 0x%llx (%lld) | name: '%s' | arch: '%s' | size: %zu MB | n_ctx: %d | template: %s",
         (unsigned long long)reinterpret_cast<uintptr_t>(wrapper), (long long)handle, meta_name, meta_arch, file_mb, wrapper->n_ctx, has_tmpl ? "YES" : "NO");

    __android_log_print(ANDROID_LOG_INFO, "LLM_PERF",
        "=== MODEL LOAD METRICS ===\n"
        "Build Type   : %s\n"
        "Model Path   : %s\n"
        "Model Name   : %s\n"
        "Model Size   : %zu MB\n"
        "Load Time    : %lld ms\n"
        "Thread Count : %d\n"
        "Context Size : %d\n"
        "==========================",
        BUILD_TYPE_STR, path, meta_name, file_mb, (long long)load_dur_ms, wrapper->n_threads, wrapper->n_ctx
    );

    env->ReleaseStringUTFChars(model_path, path);
    return handle;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeGetModelName(
    JNIEnv* env,
    jobject obj,
    jlong model_ptr
) {
    if (model_ptr == 0) return env->NewStringUTF("");

    auto* wrapper = reinterpret_cast<LlamaContextWrapper*>(static_cast<uintptr_t>(model_ptr));
    if (!wrapper || !wrapper->is_loaded || !wrapper->model) {
        return env->NewStringUTF("");
    }

    char meta_buf[256] = {0};
    int meta_res = llama_model_meta_val_str(wrapper->model, "general.name", meta_buf, sizeof(meta_buf));

    char desc_buf[256] = {0};
    llama_model_desc(wrapper->model, desc_buf, sizeof(desc_buf));

    std::string name = (meta_res > 0 && strlen(meta_buf) > 0) ? std::string(meta_buf) : std::string(desc_buf);
    return env->NewStringUTF(name.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeGetChatTemplate(
    JNIEnv* env,
    jobject obj,
    jlong model_ptr
) {
    if (model_ptr == 0) return env->NewStringUTF("");

    auto* wrapper = reinterpret_cast<LlamaContextWrapper*>(static_cast<uintptr_t>(model_ptr));
    if (!wrapper || !wrapper->is_loaded || !wrapper->model) {
        LOGE("[LLM_NATIVE] Early Return nativeGetChatTemplate: Model wrapper is null or not loaded");
        return env->NewStringUTF("");
    }

    const char* tmpl = llama_model_chat_template(wrapper->model, nullptr);
    if (!tmpl || strlen(tmpl) == 0) {
        LOGW("[LLM_NATIVE] nativeGetChatTemplate: GGUF metadata has no chat_template");
        return env->NewStringUTF("");
    }

    LOGD("[LLM_NATIVE] nativeGetChatTemplate SUCCESS: len %zu", strlen(tmpl));
    return env->NewStringUTF(tmpl);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeApplyChatTemplate(
    JNIEnv* env,
    jobject obj,
    jlong model_ptr,
    jobjectArray roles,
    jobjectArray contents,
    jboolean add_ass
) {
    if (model_ptr == 0) return env->NewStringUTF("");

    auto* wrapper = reinterpret_cast<LlamaContextWrapper*>(static_cast<uintptr_t>(model_ptr));
    if (!wrapper || !wrapper->is_loaded || !wrapper->model) {
        LOGE("[LLM_NATIVE] nativeApplyChatTemplate: Model wrapper is null or not loaded");
        return env->NewStringUTF("");
    }

    const char* tmpl = llama_model_chat_template(wrapper->model, nullptr);
    if (!tmpl || strlen(tmpl) == 0) {
        LOGW("[LLM_NATIVE] nativeApplyChatTemplate: No chat template in model metadata");
        return env->NewStringUTF("");
    }

    jsize msg_count = env->GetArrayLength(roles);
    if (msg_count == 0 || msg_count != env->GetArrayLength(contents)) {
        LOGE("[LLM_NATIVE] nativeApplyChatTemplate: Invalid message count");
        return env->NewStringUTF("");
    }

    std::vector<llama_chat_message> chat_msgs(msg_count);
    std::vector<std::string> role_strs(msg_count);
    std::vector<std::string> content_strs(msg_count);

    for (jsize i = 0; i < msg_count; i++) {
        jstring jrole = (jstring)env->GetObjectArrayElement(roles, i);
        jstring jcontent = (jstring)env->GetObjectArrayElement(contents, i);

        const char* r_str = env->GetStringUTFChars(jrole, nullptr);
        const char* c_str = env->GetStringUTFChars(jcontent, nullptr);

        role_strs[i] = r_str ? r_str : "";
        content_strs[i] = c_str ? c_str : "";

        if (r_str) env->ReleaseStringUTFChars(jrole, r_str);
        if (c_str) env->ReleaseStringUTFChars(jcontent, c_str);

        env->DeleteLocalRef(jrole);
        env->DeleteLocalRef(jcontent);

        chat_msgs[i].role = role_strs[i].c_str();
        chat_msgs[i].content = content_strs[i].c_str();
    }

    int32_t req_len = llama_chat_apply_template(tmpl, chat_msgs.data(), chat_msgs.size(), add_ass, nullptr, 0);
    if (req_len <= 0) {
        LOGW("[LLM_NATIVE] llama_chat_apply_template initial dry run returned code %d", req_len);
        return env->NewStringUTF("");
    }

    std::vector<char> buf(req_len + 1, 0);
    int32_t formatted_len = llama_chat_apply_template(tmpl, chat_msgs.data(), chat_msgs.size(), add_ass, buf.data(), buf.size());
    if (formatted_len < 0) {
        LOGW("[LLM_NATIVE] llama_chat_apply_template failed with code %d", formatted_len);
        return env->NewStringUTF("");
    }

    LOGD("[LLM_NATIVE] llama_chat_apply_template SUCCESS (%d bytes)", formatted_len);
    return env->NewStringUTF(buf.data());
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeCancelInference(
    JNIEnv* env,
    jobject obj
) {
    LOGI("[LLM_NATIVE] nativeCancelInference: Setting cancel flag to true");
    g_cancel_requested.store(true);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeGenerateStream(
    JNIEnv* env,
    jobject obj,
    jlong model_ptr,
    jstring prompt,
    jfloat temp,
    jfloat top_p,
    jfloat repeat_penalty,
    jint max_tokens,
    jobject callback
) {
    auto t_start = std::chrono::high_resolution_clock::now();

    // ALWAYS reset cancel requested flag FIRST
    g_cancel_requested.store(false);

    if (model_ptr == 0) {
        LOGE("[LLM_NATIVE] Early Return nativeGenerateStream: model_ptr is 0");
        return JNI_FALSE;
    }

    auto* wrapper = reinterpret_cast<LlamaContextWrapper*>(static_cast<uintptr_t>(model_ptr));
    if (!wrapper || !wrapper->is_loaded || !wrapper->model || !wrapper->ctx || !wrapper->vocab) {
        LOGE("[LLM_NATIVE] Early Return nativeGenerateStream: Invalid pointer state. model_ptr=0x%llx (wrapper: %p, loaded: %d, model: %p, ctx: %p, vocab: %p)",
             (unsigned long long)model_ptr, wrapper, wrapper ? wrapper->is_loaded : 0,
             wrapper ? wrapper->model : nullptr, wrapper ? wrapper->ctx : nullptr, wrapper ? wrapper->vocab : nullptr);
        return JNI_FALSE;
    }

    char meta_name[256] = {0};
    llama_model_meta_val_str(wrapper->model, "general.name", meta_name, sizeof(meta_name));

    LOGI("[LLM_NATIVE] LLM_START: nativeGenerateStream started for handle 0x%llx. n_ctx=%d, threads=%d, build=%s",
         (unsigned long long)model_ptr, wrapper->n_ctx, wrapper->n_threads, BUILD_TYPE_STR);

    const char* prompt_str = env->GetStringUTFChars(prompt, nullptr);
    std::string raw_prompt(prompt_str ? prompt_str : "");
    if (prompt_str) {
        env->ReleaseStringUTFChars(prompt, prompt_str);
    }

    if (raw_prompt.empty()) {
        LOGE("[LLM_NATIVE] Early Return: Raw prompt string is empty");
        return JNI_FALSE;
    }

    jclass callback_class = env->GetObjectClass(callback);
    jmethodID on_chunk_method = env->GetMethodID(callback_class, "onChunk", "(Ljava/lang/String;)V");

    if (!on_chunk_method) {
        LOGE("[LLM_NATIVE] Early Return: Failed to find onChunk method on callback object");
        return JNI_FALSE;
    }

    // Tokenize prompt with add_special = false (since chat template already formatted BOS/EOS)
    int n_tokens_alloc = raw_prompt.length() + 32;
    std::vector<llama_token> tokens(n_tokens_alloc);

    auto t_tok_start = std::chrono::high_resolution_clock::now();
    int n_tokens = llama_tokenize(
        wrapper->vocab,
        raw_prompt.c_str(),
        raw_prompt.length(),
        tokens.data(),
        tokens.size(),
        false, // add_special = false
        true   // parse_special = true
    );

    if (n_tokens < 0) {
        n_tokens_alloc = -n_tokens;
        tokens.resize(n_tokens_alloc);
        n_tokens = llama_tokenize(
            wrapper->vocab,
            raw_prompt.c_str(),
            raw_prompt.length(),
            tokens.data(),
            tokens.size(),
            false,
            true
        );
    }

    auto t_tok_end = std::chrono::high_resolution_clock::now();
    auto tok_dur_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_tok_end - t_tok_start).count();

    if (n_tokens <= 0) {
        LOGE("[LLM_NATIVE] Tokenize error: llama_tokenize returned %d", n_tokens);
        return JNI_FALSE;
    }

    tokens.resize(n_tokens);
    LOGI("[LLM_NATIVE] Tokenized prompt into %d tokens in %lld ms (n_ctx=%d)", n_tokens, (long long)tok_dur_ms, wrapper->n_ctx);

    // Validate prompt size against context window
    if (n_tokens > wrapper->n_ctx) {
        LOGE("[LLM_NATIVE] ERROR: Prompt token count (%d) exceeds context size n_ctx (%d)", n_tokens, wrapper->n_ctx);
        jstring jerr = env->NewStringUTF("Error: Prompt token count exceeds context limit (n_ctx).");
        env->CallVoidMethod(callback, on_chunk_method, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    // Clear memory / KV cache metadata (do not clear memory data buffers)
    llama_memory_clear(llama_get_memory(wrapper->ctx), false);

    // Prompt prefill
    auto t_prefill_start = std::chrono::high_resolution_clock::now();
    llama_batch batch = llama_batch_get_one(tokens.data(), n_tokens);
    int decode_res = llama_decode(wrapper->ctx, batch);
    auto t_prefill_end = std::chrono::high_resolution_clock::now();
    auto prefill_dur_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_prefill_end - t_prefill_start).count();
    double prefill_tps = prefill_dur_ms > 0 ? (n_tokens * 1000.0 / prefill_dur_ms) : 0.0;

    if (decode_res != 0) {
        LOGE("[LLM_NATIVE] Error: llama_decode failed for prompt batch with code %d", decode_res);
        return JNI_FALSE;
    }

    LOGI("[LLM_NATIVE] PREFILL_DONE: %d prompt tokens evaluated in %lld ms (%.2f tok/s)",
         n_tokens, (long long)prefill_dur_ms, prefill_tps);

    // Sampler chain initialization
    llama_sampler_chain_params sparams = { false };
    llama_sampler* chain = llama_sampler_chain_init(sparams);
    int32_t n_vocab = llama_vocab_n_tokens(wrapper->vocab);
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(n_vocab, 64, repeat_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temp));
    if (temp <= 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(chain, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    // Autoregressive sampling loop
    int generated_count = 0;
    std::string current_utf8_buffer = "";
    auto t_gen_start = std::chrono::high_resolution_clock::now();
    long long ttft_ms = 0;
    bool first_chunk_logged = false;
    std::string exit_reason = "MAX_TOKENS";

    while (generated_count < max_tokens) {
        if (g_cancel_requested.load()) {
            exit_reason = "CANCELLED";
            break;
        }

        llama_token id = llama_sampler_sample(chain, wrapper->ctx, -1);

        if (llama_vocab_is_eog(wrapper->vocab, id)) {
            LOGD("[LLM_NATIVE] Generation hit EOG token (ID %d) at count %d", id, generated_count);
            exit_reason = "EOS_TOKEN";
            break;
        }

        char piece_buf[128];
        int piece_len = llama_token_to_piece(wrapper->vocab, id, piece_buf, sizeof(piece_buf), 0, true);

        if (piece_len > 0) {
            std::string piece(piece_buf, piece_len);
            current_utf8_buffer += piece;

            if (!first_chunk_logged) {
                auto now = std::chrono::high_resolution_clock::now();
                ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(now - t_gen_start).count();
                LOGI("[LLM_NATIVE] TTFT: First token in %lld ms", (long long)ttft_ms);
                first_chunk_logged = true;
            }

            jstring jchunk = env->NewStringUTF(current_utf8_buffer.c_str());
            if (jchunk) {
                env->CallVoidMethod(callback, on_chunk_method, jchunk);
                env->DeleteLocalRef(jchunk);
                current_utf8_buffer.clear();
            }
        }

        generated_count++;
        llama_sampler_accept(chain, id);

        llama_batch next_batch = llama_batch_get_one(&id, 1);
        int step_decode = llama_decode(wrapper->ctx, next_batch);
        if (step_decode != 0) {
            LOGE("[LLM_NATIVE] Error: llama_decode step failed with code %d", step_decode);
            exit_reason = "DECODE_ERROR";
            break;
        }
    }

    llama_sampler_free(chain);

    auto t_gen_end = std::chrono::high_resolution_clock::now();
    auto gen_dur_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_gen_end - t_gen_start).count();
    double gen_tps = gen_dur_ms > 0 ? (generated_count * 1000.0 / gen_dur_ms) : 0.0;
    auto total_dur_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_gen_end - t_start).count();

    LOGI("[LLM_NATIVE] GEN_DONE: Generated %d tokens in %lld ms (%.2f tok/s) | Exit Reason: %s",
         generated_count, (long long)gen_dur_ms, gen_tps, exit_reason.c_str());

    __android_log_print(ANDROID_LOG_INFO, "LLM_PERF",
        "=== PERFORMANCE METRICS ===\n"
        "Build Type       : %s\n"
        "Model Name       : %s\n"
        "Thread Count     : %d\n"
        "Prompt Tokens    : %d\n"
        "Prompt Eval Time : %lld ms (%.2f tok/s)\n"
        "TTFT             : %lld ms\n"
        "Generated Tokens : %d\n"
        "Generation Time  : %lld ms (%.2f tok/s)\n"
        "Total Stream Time: %lld ms\n"
        "Exit Reason      : %s\n"
        "===========================",
        BUILD_TYPE_STR,
        meta_name,
        wrapper->n_threads,
        n_tokens,
        (long long)prefill_dur_ms, prefill_tps,
        (long long)ttft_ms,
        generated_count,
        (long long)gen_dur_ms, gen_tps,
        (long long)total_dur_ms,
        exit_reason.c_str()
    );

    LOGI("[LLM_NATIVE] llama_perf_context_print output:");
    llama_perf_context_print(wrapper->ctx);

    if (generated_count == 0 && exit_reason != "CANCELLED") {
        jstring jeog = env->NewStringUTF("Error: Model finished at first token (EOS)");
        env->CallVoidMethod(callback, on_chunk_method, jeog);
        env->DeleteLocalRef(jeog);
    }

    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_wearableai_LlamaCppManager_nativeFreeModel(
    JNIEnv* env,
    jobject obj,
    jlong model_ptr
) {
    if (model_ptr == 0) return;

    std::lock_guard<std::mutex> lock(g_llama_mutex);
    g_cancel_requested.store(false);

    auto* wrapper = reinterpret_cast<LlamaContextWrapper*>(static_cast<uintptr_t>(model_ptr));
    if (wrapper) {
        LOGI("[LLM_NATIVE] nativeFreeModel: Freeing llama context and model at 0x%llx", (unsigned long long)model_ptr);
        if (wrapper->ctx) llama_free(wrapper->ctx);
        if (wrapper->model) llama_model_free(wrapper->model);
        delete wrapper;
    }
}
