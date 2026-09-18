package com.codemark.common.utils;

import lombok.Data;

import java.util.List;

@Data
public class UserContext {
    private Long userid;
    private List<String> roles;
}
