package com.example.studyroom;

import com.example.studyroom.common.BizException;
import com.example.studyroom.controller.AdminController;
import com.example.studyroom.entity.Reservation;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.entity.User;
import com.example.studyroom.event.SeatReleasedEvent;
import com.example.studyroom.mapper.ReservationMapper;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.mapper.UserMapper;
import com.example.studyroom.mapper.WaitlistMapper;
import com.example.studyroom.security.UserContext;
import com.example.studyroom.service.AuthService;
import com.example.studyroom.service.DelayQueueService;
import com.example.studyroom.service.ReservationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端安全回归测试
 * 盯住两个真实存在过的缺陷：
 *   1. /api/admin/table?name=user 直接返回实体，BCrypt 密码哈希跟着出网
 *   2. 管理员强制取消复用用户取消的 UPDATE —— 候补不递补，还白扣用户当月配额
 */
@ExtendWith(MockitoExtension.class)
class AdminSafetyTest {

    @Mock
    private ReservationMapper reservationMapper;
    @Mock
    private SeatMapper seatMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private WaitlistMapper waitlistMapper;
    @Mock
    private DelayQueueService delayQueueService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private AuthService authService;
    @Mock
    private StringRedisTemplate stringRedisTemplate;

    private ReservationService reservationService;

    @BeforeEach
    void setUp() {
        reservationService = new ReservationService(reservationMapper, seatMapper, userMapper,
                delayQueueService, eventPublisher, 15, 3, 15, 30);
    }

    private Reservation activeReservation() {
        Reservation r = new Reservation();
        r.setId(7L);
        r.setUserId(1L);
        r.setSeatId(5L);
        r.setReserveDate(LocalDate.now().plusDays(1));
        r.setSlotCode("MORNING");
        r.setSlotStart(LocalDateTime.now().plusDays(1).withHour(8).withMinute(0));
        r.setStatus(1);        // 已签到
        r.setActiveFlag(1);    // 仍占用
        return r;
    }

    @Test
    void adminCancelSkipsQuotaAndTriggersPromotion() {
        when(reservationMapper.selectById(7L)).thenReturn(activeReservation());
        when(reservationMapper.casAdminCancel(anyLong(), any(LocalDateTime.class))).thenReturn(1);

        reservationService.adminCancel(7L);

        // 配额统计不该被调用：管理员取消不能占用户额度
        verify(reservationMapper, never()).countCancelled(anyLong(), any(), any());
        // 已取消的记录不再需要超时释放任务
        verify(delayQueueService).remove(7L);
        // 座位释放事件必须发出去，否则候补永远不会被递补
        ArgumentCaptor<SeatReleasedEvent> captor = ArgumentCaptor.forClass(SeatReleasedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertEquals(5L, captor.getValue().getSeatId());
        assertEquals("MORNING", captor.getValue().getSlotCode());
    }

    @Test
    void adminCancelRejectsReservationAlreadyFinished() {
        Reservation finished = activeReservation();
        finished.setActiveFlag(null);   // 已取消或已过期释放
        when(reservationMapper.selectById(7L)).thenReturn(finished);

        assertThrows(BizException.class, () -> reservationService.adminCancel(7L));

        verify(reservationMapper, never()).casAdminCancel(anyLong(), any(LocalDateTime.class));
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void passwordHashNeverLeavesTheProcess() throws Exception {
        User user = new User();
        user.setId(1L);
        user.setUsername("demo");
        user.setPassword("$2a$10$abcdefghijklmnopqrstuv");

        String json = new ObjectMapper().writeValueAsString(user);

        assertTrue(json.contains("\"demo\""));
        assertFalse(json.contains("password"));
        assertFalse(json.contains("$2a$"));
    }

    /** 删除座位：检查与删除必须由同一条 SQL 完成，不能再走「先 count 再 delete」 */
    @Test
    void deleteSeatIsRejectedWhenStillOccupied() {
        when(seatMapper.selectById(5L)).thenReturn(seat());
        when(seatMapper.deleteIfIdle(5L)).thenReturn(0);   // 有活跃预约/候补，SQL 里没删掉

        assertThrows(BizException.class, () -> adminController().deleteSeat(5L));

        verify(seatMapper, never()).deleteById(anyLong());
    }

    @Test
    void deleteSeatSucceedsWhenIdle() {
        when(seatMapper.selectById(5L)).thenReturn(seat());
        when(seatMapper.deleteIfIdle(5L)).thenReturn(1);

        adminController().deleteSeat(5L);

        verify(seatMapper).deleteIfIdle(5L);
    }

    /** 删除用户：不允许删掉当前登录的管理员自己 */
    @Test
    void deleteUserRejectsDeletingSelf() {
        User admin = new User();
        admin.setId(1L);
        admin.setUsername("admin");
        when(userMapper.selectById(1L)).thenReturn(admin);
        UserContext.set(1L, 1);
        try {
            assertThrows(BizException.class, () -> adminController().deleteUser(1L));
            verify(userMapper, never()).deleteById(anyLong());
        } finally {
            UserContext.clear();
        }
    }

    private AdminController adminController() {
        return new AdminController(userMapper, seatMapper, reservationMapper, waitlistMapper,
                reservationService, authService, stringRedisTemplate);
    }

    private Seat seat() {
        Seat s = new Seat();
        s.setId(5L);
        s.setRoomNo("A101");
        s.setSeatNo("01");
        s.setStatus(1);
        return s;
    }
}
