package com.rmrx.delvequery.metadata;

/** One harvest stage (catalog, statistics, ...). Beans run in {@link org.springframework.core.annotation.Order}. */
public interface HarvestStage {

    String name();

    void run(HarvestContext ctx);
}
