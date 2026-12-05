package com.rmrx.delvequery.metadata;

import com.rmrx.delvequery.metadata.knowledge.Vocabulary.Stage;

/** One harvest stage (catalog, statistics, ...). Beans run in {@link org.springframework.core.annotation.Order}. */
public interface HarvestStage {

    Stage stage();

    void run(HarvestContext ctx);
}
