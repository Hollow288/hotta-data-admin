package com.hollow.build.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.io.Serializable;

@Data
@Builder
public class ImageForm implements Serializable {

    @Schema(description = "会话ID")
    private String memoryId;

    @Schema(description = "消息内容")
    private String message;

    @Schema(description = "可选模型名称；图片生成默认使用配置的图像模型，图片识别默认使用配置的文本模型")
    private String model;

    @Schema(description = "可选思考强度（仅图片识别生效，对应上游 reasoning_effort，如 none / minimal / low / medium / high / xhigh）；不传或为空时使用配置的默认值（缺省 high）")
    private String reasoningEffort;

    @Schema(description = "原图片内容")
    private String data;

    @Schema(description = "原图片格式")
    private String mimeType;

    @Schema(description = "图片比例")
    private String aspectRatio;
}
