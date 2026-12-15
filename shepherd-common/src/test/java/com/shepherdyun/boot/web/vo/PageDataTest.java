package com.shepherdyun.boot.web.vo;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PageDataTest {

    @Test
    void of_exposes_all_paging_meta_and_records() {
        PageData<String> data = PageData.of(23, 3, 2, 10, List.of("a", "b"));

        assertThat(data.getTotal()).isEqualTo(23);
        assertThat(data.getPages()).isEqualTo(3);
        assertThat(data.getPageNum()).isEqualTo(2);
        assertThat(data.getPageSize()).isEqualTo(10);
        assertThat(data.getRecords()).containsExactly("a", "b");
    }
}
