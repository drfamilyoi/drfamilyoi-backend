package com.dfoi.drfamilyoi.common;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
public class PageDto {
    private int size;
    private int number;
    private int totalPages;
    private long totalElements;
    private boolean first;
    private boolean last;
    private List<?> content;

    public PageDto(int size, int number, int totalPages, long totalElements,
                   boolean first, boolean last, List<?> content) {
        this.size = size;
        this.number = number;
        this.totalPages = totalPages;
        this.totalElements = totalElements;
        this.first = first;
        this.last = last;
        this.content = content;
    }
}
