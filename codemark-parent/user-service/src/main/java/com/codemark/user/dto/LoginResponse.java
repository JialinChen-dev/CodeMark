package com.codemark.user.dto;

import jakarta.annotation.Resource;
import lombok.Data;

@Data
public class LoginResponse {
    private String token;
    private Long userid;
    private String nickname;
}
