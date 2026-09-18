package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.Notification;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 系统通知表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

}
