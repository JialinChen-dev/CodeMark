package com.codemark.interaction.service.impl;

import com.codemark.interaction.entity.Notification;
import com.codemark.interaction.mapper.NotificationMapper;
import com.codemark.interaction.service.NotificationService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 系统通知表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class NotificationServiceImpl extends ServiceImpl<NotificationMapper, Notification> implements NotificationService {

}
