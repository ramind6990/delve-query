package com.rmrx.delvequery.metadata.batch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.rmrx.delvequery.metadata.batch.TableOrder.Link;
import org.junit.jupiter.api.Test;

class TableOrderTest {

    @Test
    void parentsComeBeforeChildren() {
        // 1 <- 2 <- 3, 1 <- 3, 4 alone, 5 references itself
        Map<Long, Integer> levels = TableOrder.levels(List.of(1L, 2L, 3L, 4L, 5L),
                List.of(new Link(2, 1), new Link(3, 2), new Link(3, 1), new Link(5, 5)));
        assertThat(levels).containsExactlyInAnyOrderEntriesOf(Map.of(1L, 0, 2L, 1, 3L, 2, 4L, 0, 5L, 0));
    }

    @Test
    void cycleGoesOnTheNextLevelTogether() {
        // 1 root; 2 <-> 3 cycle under 1; 4 child of 3; link to an unknown relation is ignored
        Map<Long, Integer> levels = TableOrder.levels(List.of(1L, 2L, 3L, 4L),
                List.of(new Link(2, 1), new Link(2, 3), new Link(3, 2), new Link(4, 3), new Link(4, 99)));
        assertThat(levels).containsExactlyInAnyOrderEntriesOf(Map.of(1L, 0, 2L, 1, 3L, 1, 4L, 2));
    }
}
