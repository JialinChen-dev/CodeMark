package com.codemark.user.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserUpdate {
    @Size(max = 64)
    private String nickname;
    @Size(max = 255)
    private String avatar;
    @Size(max = 255)
    private String bio;
}
