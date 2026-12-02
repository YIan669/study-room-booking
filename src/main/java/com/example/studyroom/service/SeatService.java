package com.example.studyroom.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.studyroom.entity.Reservation;
import com.example.studyroom.entity.Seat;
import com.example.studyroom.mapper.ReservationMapper;
import com.example.studyroom.mapper.SeatMapper;
import com.example.studyroom.vo.SeatView;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 座位查询服务
 */
@Service
public class SeatService {

    private final SeatMapper seatMapper;
    private final ReservationMapper reservationMapper;

    public SeatService(SeatMapper seatMapper, ReservationMapper reservationMapper) {
        this.seatMapper = seatMapper;
        this.reservationMapper = reservationMapper;
    }

    /**
     * 座位图：某天某时段的座位列表及占用状态
     * 两次查询够用（一次座位、一次占用），不逐座位查库
     */
    public List<SeatView> listBySlot(LocalDate date, String slotCode, Long userId) {
        List<Seat> seats = seatMapper.selectList(Wrappers.<Seat>lambdaQuery()
                .eq(Seat::getStatus, 1)
                .orderByAsc(Seat::getRoomNo)
                .orderByAsc(Seat::getSeatNo));

        // 该时段所有被占用的座位
        Set<Long> occupied = new HashSet<>(reservationMapper.selectOccupiedSeatIds(date, slotCode));

        // 自己在此时段占的座位
        Set<Long> mine = reservationMapper.selectList(Wrappers.<Reservation>lambdaQuery()
                        .eq(Reservation::getUserId, userId)
                        .eq(Reservation::getReserveDate, date)
                        .eq(Reservation::getSlotCode, slotCode)
                        .eq(Reservation::getActiveFlag, 1))
                .stream().map(Reservation::getSeatId).collect(Collectors.toSet());

        return seats.stream().map(s -> {
            SeatView v = new SeatView();
            v.setId(s.getId());
            v.setRoomNo(s.getRoomNo());
            v.setSeatNo(s.getSeatNo());
            v.setHasSocket(s.getHasSocket() != null && s.getHasSocket() == 1);
            v.setOccupied(occupied.contains(s.getId()));
            v.setMine(mine.contains(s.getId()));
            return v;
        }).toList();
    }
}
