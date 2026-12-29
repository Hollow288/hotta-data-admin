package com.hollow.build.ai.service.impl;

import com.hollow.build.ai.client.openai.ChatRequest;
import com.hollow.build.ai.client.openai.ChatResult;
import com.hollow.build.ai.client.openai.OpenAiChatClient;
import com.hollow.build.ai.client.openai.OpenAiImageClient;
import com.hollow.build.ai.client.openai.OpenAiImageResult;
import com.hollow.build.ai.config.AiConfigurationProperties;
import com.hollow.build.ai.dto.ChatForm;
import com.hollow.build.ai.dto.ImageForm;
import com.hollow.build.utils.RedisUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiChatServiceImplTest {

    private OpenAiChatClient chatClient;
    private OpenAiImageClient imageClient;
    private AiConfigurationProperties properties;
    private AiChatServiceImpl service;

    @BeforeEach
    void setUp() {
        chatClient = mock(OpenAiChatClient.class);
        imageClient = mock(OpenAiImageClient.class);
        properties = mock(AiConfigurationProperties.class);
        service = new AiChatServiceImpl(chatClient, imageClient,
                properties, mock(RedisUtil.class));
    }

    @Test
    void chatPassesRequestedModelToClient() {
        when(chatClient.complete(any(ChatRequest.class))).thenReturn(reply());

        service.chat(ChatForm.builder().memoryId("session").message("hello").model("requested-text-model").build())
                .join();

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient).complete(request.capture());
        assertThat(request.getValue().getModel()).isEqualTo("requested-text-model");
    }

    @Test
    void streamPassesRequestedModelToClient() throws Exception {
        service.chatStream(ChatForm.builder().memoryId("session").message("hello")
                .model("requested-stream-model").build());

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient, timeout(2000)).stream(request.capture(), any());
        assertThat(request.getValue().getModel()).isEqualTo("requested-stream-model");
    }

    @Test
    void imagePassesRequestedModelToClient() {
        when(imageClient.generateImage(eq("draw"), isNull(), isNull(), isNull(), eq("requested-image-model")))
                .thenReturn(new OpenAiImageResult("AA==", "image/png", null));

        assertThat(service.image(ImageForm.builder().message("draw").model("requested-image-model").build())
                .join().getData()).isNotNull();

        verify(imageClient).generateImage(eq("draw"), isNull(), isNull(), isNull(),
                eq("requested-image-model"));
    }

    @Test
    void imageRecognitionPassesRequestedModelToChatClient() {
        when(chatClient.complete(any(ChatRequest.class))).thenReturn(reply());

        service.recognizeImage(ImageForm.builder().message("what is this").data("AA==")
                .mimeType("image/png").model("requested-vision-model").build()).join();

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient).complete(request.capture());
        assertThat(request.getValue().getModel()).isEqualTo("requested-vision-model");
        assertThat(request.getValue().getReasoningEffort()).isEqualTo("high");
        assertThat(request.getValue().getTimeoutSeconds()).isEqualTo(300);
    }

    @Test
    void chatDefaultsReasoningEffortToHighAndUsesConfigOrRequestOverride() {
        when(chatClient.complete(any(ChatRequest.class))).thenReturn(reply());

        service.chat(ChatForm.builder().memoryId("s1").message("hello").build()).join();

        when(properties.getTextReasoningEffort()).thenReturn("medium");
        service.chat(ChatForm.builder().memoryId("s2").message("hello").build()).join();
        service.chat(ChatForm.builder().memoryId("s3").message("hello").reasoningEffort("  low  ").build()).join();

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient, org.mockito.Mockito.times(3)).complete(request.capture());
        assertThat(request.getAllValues().get(0).getReasoningEffort()).isEqualTo("high");
        assertThat(request.getAllValues().get(1).getReasoningEffort()).isEqualTo("medium");
        assertThat(request.getAllValues().get(2).getReasoningEffort()).isEqualTo("low");
    }

    @Test
    void streamDefaultsReasoningEffortToHighUses300SecondTimeoutAndAllowsOverride() throws Exception {
        SseEmitter defaultEmitter = service.chatStream(
                ChatForm.builder().memoryId("s1").message("hello").build());
        SseEmitter overrideEmitter = service.chatStream(
                ChatForm.builder().memoryId("s2").message("hello").reasoningEffort("xhigh").build());

        assertThat(defaultEmitter.getTimeout()).isEqualTo(300_000L);
        assertThat(overrideEmitter.getTimeout()).isEqualTo(300_000L);

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient, timeout(2000).times(2)).stream(request.capture(), any());
        assertThat(request.getAllValues())
                .extracting(ChatRequest::getReasoningEffort)
                .containsExactlyInAnyOrder("high", "xhigh");
    }

    @Test
    void imageRecognitionUsesConfiguredReasoningEffortAndAllowsRequestOverride() {
        when(chatClient.complete(any(ChatRequest.class))).thenReturn(reply());
        when(properties.getTextReasoningEffort()).thenReturn("medium");

        service.recognizeImage(ImageForm.builder().data("AA==").mimeType("image/png").build()).join();
        service.recognizeImage(ImageForm.builder().data("AA==").mimeType("image/png")
                .reasoningEffort("none").build()).join();

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatClient, org.mockito.Mockito.times(2)).complete(request.capture());
        assertThat(request.getAllValues().get(0).getReasoningEffort()).isEqualTo("medium");
        assertThat(request.getAllValues().get(1).getReasoningEffort()).isEqualTo("none");
    }

    @Test
    void configurationPropertiesDefaultsTextReasoningEffortToHigh() {
        assertThat(new AiConfigurationProperties().getTextReasoningEffort()).isEqualTo("high");
    }

    private static ChatResult reply() {
        return new ChatResult(null, "reply", "model", null, null, 200, 1,
                null, null, null, null, 0, null);
    }
}
