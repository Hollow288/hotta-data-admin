package com.hollow.build.auth.service;

import com.hollow.build.common.ApiResponse;
import com.hollow.build.auth.dto.TokenSuccessResponseDto;
import com.hollow.build.auth.dto.UserLoginRequestDto;

/**
 * 用户服务接口，提供用户认证相关功能
 */
public interface UserService {

    /**
     * 用户登录认证，验证成功后返回Token
     *
     * @param userLoginRequest 用户登录请求DTO，包含用户名和密码
     * @return 包含Token信息的响应
     */
    ApiResponse<TokenSuccessResponseDto> login(UserLoginRequestDto userLoginRequest);
}
