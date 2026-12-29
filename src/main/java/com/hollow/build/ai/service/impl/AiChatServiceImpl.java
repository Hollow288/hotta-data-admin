package com.hollow.build.ai.service.impl;

import com.hollow.build.ai.client.openai.ChatMessages;
import com.hollow.build.ai.client.openai.ChatRequest;
import com.hollow.build.ai.client.openai.ChatResult;
import com.hollow.build.ai.client.openai.OpenAiChatClient;
import com.hollow.build.ai.client.openai.OpenAiImageClient;
import com.hollow.build.ai.client.openai.OpenAiImageResult;
import com.hollow.build.common.ApiResponse;
import com.hollow.build.common.context.ContextPropagatingTaskDecorator;
import com.hollow.build.common.enums.GlobalErrorCodeConstants;
import com.hollow.build.ai.config.AiConfigurationProperties;
import com.hollow.build.ai.dto.ChatForm;
import com.hollow.build.ai.dto.ImageForm;
import com.hollow.build.ai.service.AiChatService;
import com.hollow.build.utils.RedisUtil;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * AI 聊天服务实现类，提供文本对话、图像生成、聊天记录管理及流式对话等功能。
 *
 * <p>本类只负责业务编排：会话历史（Redis）、memoryId、system prompt 拼装、{@code ApiResponse} 封装、
 * 异步与 SSE 事件编排。具体「怎么跟 AI 说话」（HTTP / 协议 / key / 限流）交给
 * {@link OpenAiChatClient} 与 {@link OpenAiImageClient}。
 */
@Slf4j
@Service
public class AiChatServiceImpl implements AiChatService {

    private static final String DEFAULT_REASONING_EFFORT = "high";
    private static final long STREAM_TIMEOUT_MILLIS = 300_000L;

    private final OpenAiChatClient openAiChatClient;
    private final OpenAiImageClient openAiImageClient;
    // 原 Gemini 注入保留作回切参考：private final GeminiImageClient geminiImageClient;
    private final AiConfigurationProperties aiConfigurationProperties;
    private final RedisUtil redisUtil;
    private final Executor taskExecutor;

    @Autowired
    public AiChatServiceImpl(OpenAiChatClient openAiChatClient,
                             OpenAiImageClient openAiImageClient,
                             AiConfigurationProperties aiConfigurationProperties,
                             RedisUtil redisUtil,
                             @Qualifier("taskExecutor") Executor taskExecutor) {
        this.openAiChatClient = openAiChatClient;
        this.openAiImageClient = openAiImageClient;
        // 原 Gemini 注入保留作回切参考：this.geminiImageClient = geminiImageClient;
        this.aiConfigurationProperties = aiConfigurationProperties;
        this.redisUtil = redisUtil;
        this.taskExecutor = taskExecutor;
    }

    public AiChatServiceImpl(OpenAiChatClient openAiChatClient,
                             OpenAiImageClient openAiImageClient,
                             AiConfigurationProperties aiConfigurationProperties,
                             RedisUtil redisUtil) {
        this(openAiChatClient, openAiImageClient, aiConfigurationProperties, redisUtil, defaultVirtualExecutor());
    }

    private static Executor defaultVirtualExecutor() {
        TaskExecutorAdapter adapter = new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
        adapter.setTaskDecorator(new ContextPropagatingTaskDecorator());
        return adapter;
    }

    /**
     * 异步发送文本聊天请求，支持多轮对话。
     * 聊天历史通过 Redis 进行缓存，超时时间为 1 小时。
     *
     * @param chatForm 聊天表单，包含消息内容和会话标识
     * @return 异步返回包含 AI 回复的聊天表单
     */
    @Override
    @Async("taskExecutor")
    public CompletableFuture<ApiResponse<ChatForm>> chat(ChatForm chatForm) {
        try {
            String memoryId = resolveMemoryId(chatForm.getMemoryId());
            String redisKey = "chat:" + memoryId;

            // 多轮对话依赖完整 messages 历史：先还原 Redis 历史，再把本轮用户消息追加到末尾。
            List<Map<String, Object>> messages = loadHistory(redisKey);
            messages.add(ChatMessages.user(chatForm.getMessage()));

            ChatResult result = openAiChatClient.complete(
                    ChatRequest.builder()
                            .messages(messages)
                            .model(chatForm.getModel())
                            .reasoningEffort(resolveReasoningEffort(chatForm.getReasoningEffort()))
                            .temperature(1)
                            .build());

            if (result.isError()) {
                return CompletableFuture.completedFuture(
                        new ApiResponse<>(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                                result.errorMessage(), null));
            }

            String reply = result.content();
            messages.add(ChatMessages.assistant(reply));
            // 只在 AI 成功返回后写回历史，避免把失败请求或空回复污染后续上下文。
            redisUtil.set(redisKey, JSON.toJSONString(messages), 3600);

            return CompletableFuture.completedFuture(
                    ApiResponse.success(ChatForm.builder()
                            .memoryId(memoryId)
                            .message(reply)
                            .build()));
        } catch (Exception e) {
            log.error("AI 调用处理异常", e);
            return internalError();
        }
    }

    /**
     * 异步发送图像生成请求，调用 OpenAI Image API 生成图片。
     *
     * @param imageForm 图像表单，包含提示文本及可选的参考图片数据
     * @return 异步返回包含生成图片 Base64 数据和 MIME 类型的响应
     */
    @Async("taskExecutor")
    @Override
    public CompletableFuture<ApiResponse<ImageForm>> image(ImageForm imageForm) {
        try {
            // 图片生成是一次性请求，不参与 chat:* 会话历史；参考图和比例直接透传给 OpenAI 客户端。
            OpenAiImageResult result = openAiImageClient.generateImage(
                    imageForm.getMessage(), imageForm.getData(), imageForm.getMimeType(),
                    imageForm.getAspectRatio(), imageForm.getModel());

            // 原 Gemini 调用保留作回切参考：
            // GeminiImageResult result = geminiImageClient.generateImage(
            //         imageForm.getMessage(), imageForm.getData(), imageForm.getMimeType(),
            //         imageForm.getAspectRatio());

            if (result.isError()) {
                return CompletableFuture.completedFuture(
                        new ApiResponse<>(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                                result.errorMessage(), null));
            }

            return CompletableFuture.completedFuture(
                    ApiResponse.success(ImageForm.builder()
                            .data(result.data())
                            .mimeType(result.mimeType())
                            .build()));
        } catch (Exception e) {
            log.error("AI 调用处理异常", e);
            return internalError();
        }
    }

    /**
     * 异步识别图片内容。复用 text 模型（OpenAI Chat Completions 兼容）接口，
     * 把图片以 data URL 形式拼进 user message 的 multipart content，由具备视觉能力的对话模型返回文本描述。
     * 一次性请求，不读写 Redis 历史。
     *
     * @param imageForm 图像表单，需提供 base64 data 和 mimeType，可选 message 作为提问
     * @return 异步返回包含 AI 识别文本的响应
     */
    @Override
    @Async("taskExecutor")
    public CompletableFuture<ApiResponse<ChatForm>> recognizeImage(ImageForm imageForm) {
        try {
            // 视觉识别要求图片数据和 MIME 类型同时存在；客户端会把纯 base64 拼成 data URL。
            if (imageForm == null
                    || StringUtils.isBlank(imageForm.getData())
                    || StringUtils.isBlank(imageForm.getMimeType())) {
                return CompletableFuture.completedFuture(
                        new ApiResponse<>(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                                "图片数据或类型不能为空", null));
            }

            String question = StringUtils.isNotBlank(imageForm.getMessage())
                    ? imageForm.getMessage()
                    : "请描述这张图片的内容。";

            List<Map<String, Object>> messages = new ArrayList<>();
            String systemPrompt = aiConfigurationProperties.getTextDefaultPrompt();
            if (StringUtils.isNotBlank(systemPrompt)) {
                messages.add(ChatMessages.system(systemPrompt));
            }
            // OpenAI 兼容视觉接口要求一条 user message 内同时包含 text part 与 image_url part。
            messages.add(ChatMessages.userWithImage(question, imageForm.getMimeType(), imageForm.getData()));

            ChatResult result = openAiChatClient.complete(
                    ChatRequest.builder()
                            .messages(messages)
                            .model(imageForm.getModel())
                            .reasoningEffort(resolveReasoningEffort(imageForm.getReasoningEffort()))
                            .temperature(1)
                            .build());

            if (result.isError()) {
                return CompletableFuture.completedFuture(
                        new ApiResponse<>(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                                result.errorMessage(), null));
            }

            return CompletableFuture.completedFuture(
                    ApiResponse.success(ChatForm.builder()
                            .memoryId(imageForm.getMemoryId())
                            .message(result.content())
                            .build()));
        } catch (Exception e) {
            log.error("AI 调用处理异常", e);
            return internalError();
        }
    }

    /**
     * 清除指定会话的聊天记录，从 Redis 中删除对应的历史消息。
     *
     * @param chatForm 聊天表单，包含需要清除的会话标识 memoryId
     * @return 异步返回清理结果
     */
    @Override
    public CompletableFuture<ApiResponse<ChatForm>> remove(ChatForm chatForm) {
        try {
            String memoryId = chatForm.getMemoryId();
            if (memoryId == null || memoryId.isBlank()) {
                return CompletableFuture.completedFuture(
                        new ApiResponse<>(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                                "未找到对应的临时聊天记录", null));
            }
            redisUtil.removeKey("chat:" + memoryId);

            return CompletableFuture.completedFuture(
                    ApiResponse.success(ChatForm.builder()
                            .memoryId(memoryId)
                            .message("清理成功")
                            .build()));
        } catch (Exception e) {
            log.error("AI 调用处理异常", e);
            return internalError();
        }
    }

    /**
     * 以 SSE（Server-Sent Events）流式方式进行聊天对话，实时推送 AI 回复内容。
     * 聊天历史同样会保存至 Redis。
     *
     * @param chatForm 聊天表单，包含消息内容和会话标识
     * @return SSE 事件发射器，用于向客户端推送流式数据
     */
    @Override
    public SseEmitter chatStream(ChatForm chatForm) {
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);

        CompletableFuture.runAsync(() -> {
            try {
                String memoryId = resolveMemoryId(chatForm.getMemoryId());
                String redisKey = "chat:" + memoryId;

                // 流式对话与普通对话共用同一份 Redis 历史，保证两种入口可以延续上下文。
                List<Map<String, Object>> messages = loadHistory(redisKey);
                messages.add(ChatMessages.user(chatForm.getMessage()));

                StringBuilder fullReply = new StringBuilder();
                // 首个事件先把 memoryId 返回给前端，新会话可立即拿到后续清理/续聊所需的 id。
                emitter.send(SseEmitter.event().data(Map.of("memoryId", memoryId)));

                openAiChatClient.stream(
                        ChatRequest.builder()
                                .messages(messages)
                                .model(chatForm.getModel())
                                .reasoningEffort(resolveReasoningEffort(chatForm.getReasoningEffort()))
                                .temperature(1)
                                .build(),
                        delta -> {
                            // SSE 只给前端推增量，但 Redis 需要保存完整 assistant 消息，因此本地同步拼接。
                            fullReply.append(delta);
                            try {
                                emitter.send(SseEmitter.event().data(Map.of("content", delta)));
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }
                        });

                messages.add(ChatMessages.assistant(fullReply.toString()));
                // 流结束后再落库，避免用户下次续聊时读到半截 assistant 回复。
                redisUtil.set(redisKey, JSON.toJSONString(messages), 3600);

                emitter.complete();
            } catch (Exception e) {
                log.error("AI 流式调用处理异常", e);
                emitter.completeWithError(e);
            }
        }, taskExecutor);

        return emitter;
    }

    /** 生成或沿用 memoryId。 */
    private String resolveMemoryId(String memoryId) {
        return (memoryId == null || memoryId.isBlank()) ? UUID.randomUUID().toString() : memoryId;
    }

    /** 解析思考强度：显式传入优先，其次使用配置默认值，未配置时回落 high。 */
    private String resolveReasoningEffort(String requested) {
        if (StringUtils.isNotBlank(requested)) {
            return requested.trim();
        }
        String configured = aiConfigurationProperties.getTextReasoningEffort();
        return StringUtils.isNotBlank(configured) ? configured.trim() : DEFAULT_REASONING_EFFORT;
    }

    /** 从 Redis 读取会话历史；无历史时初始化并按需带上 system prompt。 */
    private List<Map<String, Object>> loadHistory(String redisKey) {
        Object historyJson = redisUtil.get(redisKey);
        if (historyJson != null && !historyJson.toString().isEmpty()) {
            // Redis 里存的是 OpenAI messages 原始结构，直接反序列化后可继续追加 user/assistant。
            return JSON.parseObject(historyJson.toString(), new TypeReference<List<Map<String, Object>>>() {});
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        String systemPrompt = aiConfigurationProperties.getTextDefaultPrompt();
        if (StringUtils.isNotBlank(systemPrompt)) {
            messages.add(ChatMessages.system(systemPrompt));
        }
        return messages;
    }

    private <T> CompletableFuture<ApiResponse<T>> internalError() {
        return CompletableFuture.completedFuture(
                new ApiResponse<>(
                        GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getCode(),
                        GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR.getMsg(),
                        null));
    }
}
