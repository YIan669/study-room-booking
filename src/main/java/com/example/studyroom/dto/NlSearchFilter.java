package com.example.studyroom.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.time.LocalDate;

/**
 * 自然语言解析出的结构化筛选条件
 * 模型只负责把话翻译成这四个字段，真正的权限与库存校验仍由服务端完成
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class NlSearchFilter {

    private LocalDate date;      // 预约日期
    private String slotCode;     // 时段编码
    private Boolean hasSocket;   // 是否需要电源，null 表示不限
    private String roomNo;       // 自习室编号，null 表示不限
}
