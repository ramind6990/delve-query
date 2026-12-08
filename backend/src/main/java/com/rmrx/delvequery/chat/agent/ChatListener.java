package com.rmrx.delvequery.chat.agent;

/**
 * Hears what a run is doing, while it runs (to show progress to the user). Called on the run's thread; must not
 * block for long or throw.
 */
@FunctionalInterface
public interface ChatListener {

    ChatListener NONE = (tool, text) -> {
    };

    /**
     * @param tool the tool about to run
     * @param text what it does, for the user ("Running query")
     */
    void onActivity(String tool, String text);
}
