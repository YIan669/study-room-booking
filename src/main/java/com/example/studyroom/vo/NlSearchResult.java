package com.example.studyroom.vo;

import com.example.studyroom.dto.NlSearchFilter;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 自然语言查座位结果
 * source 标明结果来自模型解析还是本地关键词降级，便于前端提示与排查
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class NlSearchResult {

    private NlSearchFilter filter;
    private String source;          // llm / fallback
    private List<SeatView> seats;   // 仅返回当前可用的座位
    private String notice;          // 降级提示，正常时为 null
}
