# Сторонние компоненты Ladvo

[Лицензия Ladvo](LICENSE) распространяется на собственный код проекта. У моделей, библиотек и инструментов сборки свои условия. Тексты лицензий и уведомления находятся в [каталоге лицензий](app/src/main/assets/licenses/) и входят в APK в разделе `assets/licenses/`.

## Локальная диктовка

| Компонент | Назначение | Лицензия и уведомления |
| --- | --- | --- |
| [GigaAM v4](https://github.com/salute-developers/GigaAM), [CTC E2E INT8 от ai-babai](https://huggingface.co/ai-babai/gigaam-v4-onnx/tree/b383b237364db47ff2e0682cde51be5396c97b7b/ctc-e2e) | Распознавание речи | [MIT, Giga](app/src/main/assets/licenses/gigaam.txt) |
| [GigaAM v4 E2E RNN-T 640 мс, INT8 от ai-babai](https://huggingface.co/ai-babai/gigaam-v4-onnx/tree/b383b237364db47ff2e0682cde51be5396c97b7b/rnnt-streaming-640ms) | Потоковое распознавание речи | [MIT, Giga](app/src/main/assets/licenses/gigaam.txt), [уведомление об энкодере](app/src/main/assets/licenses/models.txt) и [Apache-2.0](app/src/main/assets/licenses/apache-2.0.txt) |
| [Silero VAD 6.3](https://github.com/snakers4/silero-vad/tree/v6.3) | Определение границ речи и пауз | [MIT, Silero Team](app/src/main/assets/licenses/silero.txt) |
| [ONNX Runtime Android 1.26.0](https://github.com/microsoft/onnxruntime/tree/v1.26.0) | Выполнение GigaAM и Silero VAD | [MIT, Microsoft](app/src/main/assets/licenses/onnxruntime.txt) и [уведомления об отдельных компонентах](app/src/main/assets/licenses/onnxruntime-third-party.txt) |
| [Qwen3.5-0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B), [GGUF Q5_K_M от Unsloth](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/tree/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0) | Редактирование расшифровки на устройстве | [Apache-2.0](app/src/main/assets/licenses/apache-2.0.txt) |
| [llama.cpp b9999 и ggml](https://github.com/ggml-org/llama.cpp/tree/b9999) | Запуск Qwen на процессоре | [MIT, авторы ggml](app/src/main/assets/licenses/llama.txt) |

Версии файлов моделей и контрольные суммы SHA-256 закреплены в [scripts/models.sh](scripts/models.sh). Версия и контрольная сумма исходников llama.cpp указаны в [scripts/build-native.sh](scripts/build-native.sh).

### Исходные тексты Eigen

В составе ONNX Runtime используется Eigen под [Mozilla Public License 2.0](https://www.mozilla.org/en-US/MPL/2.0/). Для версии 1.26.0 Microsoft указала [ревизию Eigen](https://github.com/microsoft/onnxruntime/blob/v1.26.0/cmake/deps.txt) и [правки при сборке](https://github.com/microsoft/onnxruntime/blob/v1.26.0/cmake/external/eigen.cmake). Доступны [архив исходников Eigen](https://github.com/eigen-mirror/eigen/archive/1d8b82b0740839c0de7f1242a3585e3390ff5f33/eigen-1d8b82b0740839c0de7f1242a3585e3390ff5f33.zip) и файлы изменений [s390x-build.patch](https://github.com/microsoft/onnxruntime/blob/v1.26.0/cmake/patches/eigen/s390x-build.patch) и [s390x-build-werror.patch](https://github.com/microsoft/onnxruntime/blob/v1.26.0/cmake/patches/eigen/s390x-build-werror.patch). Текст MPL 2.0 включён в уведомления ONNX Runtime.

## Android и сервисы Google

- [AndroidX Window и Window Core 1.5.1](https://developer.android.com/jetpack/androidx/releases/window#1.5.1) управляют раскладкой на складных экранах. [Исходники Window](https://dl.google.com/dl/android/maven2/androidx/window/window/1.5.1/window-1.5.1-sources.jar), [Kotlin Standard Library 2.2.10](https://github.com/JetBrains/kotlin/tree/v2.2.10/libraries/stdlib) и [kotlinx.coroutines 1.10.2](https://github.com/Kotlin/kotlinx.coroutines/tree/1.10.2) распространяются по Apache-2.0.
- [ML Kit Language Identification 17.0.6](https://developers.google.com/ml-kit/language/identification/android) определяет язык текста. [ML Kit GenAI Speech Recognition 1.0.0-beta1](https://developers.google.com/ml-kit/genai/speech-recognition/android) обеспечивает режимы Basic и Advanced. Веса Gemini в APK не входят.
- Для этих SDK действуют [условия ML Kit](https://developers.google.com/ml-kit/terms). Для GenAI также действуют [дополнительные условия](https://developers.google.com/ml-kit/genai-terms), включая ограничение 18+. ML Kit обрабатывает входные данные на устройстве и может обращаться к Google за обновлениями моделей. Google получает метрики работы и использования API.
- Модули Google Play services Base 18.5.0, Basement 18.9.0 и Tasks 18.2.0 поставляются на [условиях Android SDK](https://developer.android.com/studio/terms). Среди зависимостей также есть [Guava 31.0.1-jre](https://repo.maven.apache.org/maven2/com/google/guava/guava/31.0.1-jre/guava-31.0.1-jre-sources.jar) под Apache-2.0 и [Checker Framework Qualifiers 3.12.0](https://github.com/typetools/checker-framework/blob/checker-framework-3.12.0/checker-qual/LICENSE.txt) под MIT.

При выборе OpenAI Ladvo обращается к внешнему API по HTTPS. Код SDK и веса моделей OpenAI в приложение не входят.

В состав APK включены [уведомления из библиотек Google](app/src/main/assets/licenses/google-sdk.txt), [лицензия checker-qual](app/src/main/assets/licenses/checker-qual.txt) и [уведомления для среды выполнения LLVM в составе Android NDK](app/src/main/assets/licenses/llvm-runtime.txt).

## Инструменты сборки

Для раздачи сайта и обновлений используется [Caddy](https://github.com/caddyserver/caddy/blob/v2.11.2/LICENSE) под Apache-2.0. Сервер и его образ не входят в APK.

В репозиторий включён [Gradle Wrapper 9.6.1](https://github.com/gradle/gradle/tree/v9.6.1) с [лицензией Apache-2.0](https://github.com/gradle/gradle/blob/v9.6.1/LICENSE). [Android Gradle Plugin 9.2.1](https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/9.2.1/gradle-9.2.1-sources.jar) также распространяется по Apache-2.0. Нативная библиотека собирается с Android NDK 28.2.13676358 и статической [libc++](https://developer.android.com/ndk/guides/cpp-support) под [Apache-2.0 с исключениями LLVM](https://github.com/llvm/llvm-project/blob/97a699bf4812a18fb657c2779f5296a4ab2694d2/libcxx/LICENSE.TXT).
