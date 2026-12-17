/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.content.Context;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.latin.common.ComposedData;
import helium314.keyboard.latin.dictionary.Dictionary;
import helium314.keyboard.latin.dictionary.DictionaryStats;
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion;
import helium314.keyboard.latin.utils.SuggestionResults;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Interface that facilitates interaction with different kinds of dictionaries. Provides APIs to
 * instantiate and select the correct dictionaries (based on language and settings), update entries
 * and fetch suggestions. Currently AndroidSpellCheckerService and LatinIME both use
 * DictionaryFacilitator as a client for interacting with dictionaries.
 */
public interface DictionaryFacilitator {

    String[] ALL_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_MAIN,
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    String[] DYNAMIC_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    /** The facilitator will put words into the cache whenever it decodes them. */
    void setValidSpellingWordReadCache(final LruCache<String, Boolean> cache);

    /** The facilitator will get words from the cache whenever it needs to check their spelling. */
    void setValidSpellingWordWriteCache(final LruCache<String, Boolean> cache);

    /**
     * Returns whether this facilitator is exactly for this locale.
     *
     * @param locale the locale to test against
     */
    boolean isForLocale(final Locale locale);

    interface DictionaryInitializationListener {
        void onUpdateMainDictionaryAvailability(boolean isMainDictionaryAvailable);
    }

    /**
     * Called every time {@link LatinIME} starts on a new text field.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onStartInput();

    /**
     * Called every time the {@link LatinIME} finishes with the current text field.
     * May be followed by {@link #onStartInput} again in another text field,
     * or it may be done for a while.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onFinishInput();

    /** whether a dictionary is set */
    boolean isActive();

    /** the locale provided in resetDictionaries */
    @NonNull Locale getMainLocale();

    /** the most "trusted" locale, differs from getMainLocale only if multilingual typing is used */
    @NonNull Locale getCurrentLocale();

    boolean usesSameSettings(
            @NonNull final List<Locale> locales,
            final boolean personalization
    );

    /** switches to newLocale, gets secondary locales from current settings, and sets secondary dictionaries */
    void resetDictionaries(
            final Context context,
            final Locale newLocale,
            final boolean usePersonalizedDicts,
            final boolean forceReloadMainDictionary,
            final String dictNamePrefix,
            @Nullable final DictionaryInitializationListener listener);

    /** removes the word from all editable dictionaries, and adds it to a blacklist in case it's in a read-only dictionary */
    void removeWord(String word);

    void closeDictionaries();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneInitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneUninitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    void waitForLoadingMainDictionaries(final long timeout, final TimeUnit unit)
            throws InterruptedException;

    /**
     * adds the word to user history dictionary, calls adjustConfindences, and might add it to personal dictionary if the setting is enabled
     * and [mayPromoteToPersonalDictionary] is true (false for a word learned only because the user undid an autocorrection: it only teaches the
     * decaying user history, a permanent entry would need an explicit act)
     */
    void addToUserHistory(final String suggestion, final boolean wasAutoCapitalized,
            @NonNull final NgramContext ngramContext, final long timeStampInSeconds,
            final boolean blockPotentiallyOffensive, final boolean mayPromoteToPersonalDictionary);

    /** adjust confidences for multilingual typing */
    void adjustConfidences(final String word, final boolean wasAutoCapitalized);

    /** a string with all used locales and their current confidences, null if multilingual typing is not used */
    @Nullable String localesAndConfidences();

    /** completely removes the word from user history (currently not if event is a backspace event) */
    void unlearnFromUserHistory(String word, @NonNull NgramContext ngramContext, long timeStampInSeconds, UnlearnEvent event);

    @NonNull SuggestionResults getSuggestionResults(final ComposedData composedData,
            final NgramContext ngramContext, @NonNull final Keyboard keyboard,
            final SettingsValuesForSuggestion settingsValuesForSuggestion, final int sessionId,
            final int inputStyle);

    boolean isValidSpellingWord(final String word);

    boolean isValidSuggestionWord(final String word);

    /** A word the next-word model may put on the strip: a word of the active dictionaries that is not possibly offensive while those are blocked. */
    default boolean isValidPredictionWord(final String word, final boolean blockPotentiallyOffensive) {
        return isValidSuggestionWord(word);
    }

    /**
     * The learned words and the personal dictionary may be a source of suggestions now in the field of [settingsValuesForSuggestion]
     * (PrivacyPolicy's personalized suggestions, never while locked): the one rule of the suggestions, asked by the next-word strip
     * (NextWordLearned). False where it cannot be told.
     */
    default boolean allowsUserWords(final SettingsValuesForSuggestion settingsValuesForSuggestion) {
        return false;
    }

    /**
     * Voice text (VoiceWords): the word is in a main dictionary of the active languages. Also true when that cannot be told now (a main
     * dictionary is missing or not loaded), so that nothing is changed then.
     */
    default boolean isMainDictionaryWord(final String word) {
        return true;
    }

    /**
     * Voice text (VoiceWords): the personal and learned words of the active languages, only where the field allows them as a source of
     * suggestions ([SettingsValuesForSuggestion#mPersonalized], not while locked); null otherwise and when one of them could not be read whole.
     */
    @Nullable
    default List<String> userWordsForVoice(final SettingsValuesForSuggestion settingsValuesForSuggestion) {
        return null;
    }

    /**
     * Refine (RefineAction): the frequency (0..255) of the word, spelled exactly so, in the main dictionaries of the active languages (the
     * highest of them), or {@link Dictionary#NOT_A_PROBABILITY} when there is none, when a main dictionary is not loaded or for a facilitator
     * that does not offer it. The learned and personal words are never read here.
     */
    default int getMainFrequency(final String word) {
        return Dictionary.NOT_A_PROBABILITY;
    }

    void clearUserHistoryDictionary(final Context context);

    String dump(final Context context);

    void dumpDictionaryForDebug(final String dictName);

    @NonNull List<DictionaryStats> getDictionaryStats(final Context context);

    enum UnlearnEvent { BACKSPACE, REJECTION, REVERT }
}
