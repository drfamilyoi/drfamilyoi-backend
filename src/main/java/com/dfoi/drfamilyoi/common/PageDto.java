package com.dfoi.drfamilyoi.common;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
public class PageDto {
    private int size;
    private int number;
    private int totalPages;
    private long totalElements;
    private boolean first;
    private boolean last;
    private List<?> content;
}
