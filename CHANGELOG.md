# Changelog

## 2.0.13

- A touch just below a key types that key again, as before 2.0.12: that version gave the lower half of the gap under a key to the row below, so a
  low touch typed the letter below.
- New Refine key (Settings > Toolbar, off until you turn it on) fixes spelling, capitals and the final mark in Bulgarian and English.
- Докосване малко под клавиш пак въвежда този клавиш, както преди 2.0.12: тази версия даде долната половина на разстоянието под клавиша на
  долния ред и ниско докосване въвеждаше буквата отдолу.
- Нов клавиш „Поправяне на текста“ (Настройки > Лента с инструменти, изключен, докато не го включите) за български и английски.

Details:

- Touch areas: the area of a key reaches down to the drawn top of the next row again, as in 2.0.11, so its centre is below the centre of the
  drawn key. The keys look the same. With narrow keys and a large gap (split keyboard) the low part of the gap now answers too. This also
  moves the point the auto-correction expects a tap at (it is taken from the touch area) back to where it was. Tested with the layout code
  (KeyHitTest) over a range of size settings, with the number row, split keyboard and one-handed mode, in English and Bulgarian.
- Refine: one press fixes the text before the cursor with the keyboard's own dictionaries and no network; for other languages it does nothing.
  A word is respelled only when the choice is clear; English "i" becomes "I". It is one edit: in many apps one undo gives the old text back, some
  apps merge it with the typing just before, and some have no undo. Nothing is stored or learned.
- Поправяне на текста: едно натискане поправя правописа, главните букви и въпросителния знак или точката в края на текста пред курсора, със
  собствените речници на клавиатурата и без мрежа; за другите езици не прави нищо. Дума се поправя само когато изборът е ясен; английското „i“
  става „I“. Промяната е една: в много приложения една отмяна връща стария текст, а някои приложения я сливат с въведеното малко преди това, а
  някои нямат отмяна. Нищо не се записва и не се научава.

## 2.0.12

- Touches land on the key you aim at: the space between two rows of keys is now split in the middle between the rows, so a touch just above a
  key no longer types a letter of the row above. The keys look the same.
- An update now keeps the settings you made, for example the key gap.
- Докосванията попадат върху клавиша, към който се целите: пространството между два реда клавиши вече се дели по средата между редовете и
  докосване малко над клавиш не въвежда буква от горния ред. Клавишите изглеждат същите.
- Обновяването вече запазва настройките, които сте направили, например разстоянието между клавишите.

Details:

- Update: the conversions of old settings that come from the keyboard Taen was made from (AppUpgrade) ran at every Taen update, because Taen's
  version codes are below theirs, and they reset some settings (the key gap went back to 175 %). They now run only for data of that keyboard
  (version codes 1000 to 4201); data written by a Taen version (codes 5 to 21 so far) is never changed by an update. Tested for every Taen version
  code with a value in every setting that one of the conversions reads or writes (UpgradeKeepsSettingsTest).

- Cause: a key is drawn at the top of its row with the vertical gap under it, and the area that answers touches was the whole row including that
  gap. The drawn key's centre was therefore half a gap above the centre of its touch area: 13 px at the default size settings, 30 px at key gap 250 %
  (Mi A1, 1080 x 1920 px, key gaps of 25 and 59 px), and a touch in the half of the gap that is nearer to the lower key went to the upper key. The side gap was always split in the middle.
- Fix: the border between the touch areas of two rows is the middle between the drawn bottom of the upper row and the drawn top of the lower row, computed once
  for each pair of rows, so the drawn key is in the middle of its touch area and no pixel row between two keys answers no key or two. The drawn keys, the first row's top edge and the bottom row's lower edge are unchanged. Tested with the layout code (KeyHitTest) at the
  ends of every size slider, with the number row, split keyboard and one-handed mode, in English and Bulgarian, and with taps on a Mi A1.

## 2.0.11

- Keys no longer overlap, whatever the size settings.
- Android 16: no more empty band under the keys. As under the phone's own keyboard, the bar with the buttons that hide and switch the keyboard is
  under the keys again, and the keyboard reaches as high as that keyboard.
- When there is nothing to suggest (an empty field, after a space with no next word, a field without suggestions), the strip above the keys shows
  the buttons you use most: clipboard, emoji, voice typing, undo, select all, one-handed mode and settings. Suggestions take their place as soon as
  there are any.
- Клавишите не се припокриват, каквито и да са настройките за размер.
- Android 16: празната ивица под клавишите я няма. Както при клавиатурата на телефона, под клавишите отново е лентата с бутоните за скриване и
  смяна на клавиатурата, а клавиатурата стига толкова високо, колкото и тя.
- Когато няма какво да се предложи (празно поле, след интервал без следваща дума, поле без предложения), лентата над клавишите показва най-често
  използваните бутони: клипборд, емотикони, гласово въвеждане, отмяна, избиране на всичко, режим с една ръка и настройки. Щом се появят
  предложения, те заемат мястото им.

Details:

- This version has all changes of 2.0.10 (the bottom bar and the strip with the buttons, in the summary above; their details are under 2.0.10
  below) and the size limits described next.
- Size settings: every size slider keeps its range (key height 30-150 %, bottom row 50-200 %, space under the keys 0-500 %, side padding 0-300 %,
  key gap 50-250 %, split distance 50-200 %, one-handed mode width 50-250 %, font, hint font and emoji font 50-150 %), and the range is now
  also applied to a value that was stored, imported from a profile or saved by 2.0.9: such a value is moved to the nearest end of the range, a
  value that is not a number is replaced by the default. Before, a one-handed mode width of 1000 % made the keyboard width negative, a bottom row scale of 500 % stopped the keyboard from opening ("can't (yet) deal with absolute height"), a side
  padding of 500 % left keys 9 px wide, and a key gap of 500 % left keys 46 px wide with gaps of 55 px (1008 px wide display, measured with the
  layout code).
- Gaps: the gap next to a key is at most 40 % of the key's width, and the gap between rows at most 40 % of the thinnest row, so a key is at least 1.5
  times as wide and as high as its gap. With side padding 300 % and key gap 250 % the letter keys were 25 px wide with 27 px gaps; with the number
  row, height 30 %, bottom row 200 % and space under the keys 500 % they were 7 px high with 16 px gaps (1008 x 715 and 1008 x 186 px keyboards).
  The sizes at the default settings, and at every setting where the gap stays under that limit, are unchanged.
- Text: a letter is at most 60 % of its key's height and at most its key's width, a hint at most 30 % of the key's height and small enough that
  its letters end above the top of the key's letter (measured with the font's ascent and the theme's hint offset, 15 % in the Rounded theme); a
  letter and the hint of its key therefore never share a line. With font size and hint font size at 150 % the letters touched the keys next to them and their hints
  (Pixel 8 Pro display, 1008 x 2244 px, seen on an emulator). The sizes of the default settings and of emoji keys are unchanged.

## 2.0.10

- Android 16: no more empty band under the keys. As under the phone's own keyboard, the bar with the buttons that hide and switch the keyboard is
  under the keys again, and the keyboard reaches as high as that keyboard.
- When there is nothing to suggest (an empty field, after a space with no next word, a field without suggestions), the strip above the keys shows
  the buttons you use most: clipboard, emoji, voice typing, undo, select all, one-handed mode and settings. Suggestions take their place as soon as
  there are any.
- Android 16: празната ивица под клавишите я няма. Както при клавиатурата на телефона, под клавишите отново е лентата с бутоните за скриване и
  смяна на клавиатурата, а клавиатурата стига толкова високо, колкото и тя.
- Когато няма какво да се предложи (празно поле, след интервал без следваща дума, поле без предложения), лентата над клавишите показва най-често
  използваните бутони: клипборд, емотикони, гласово въвеждане, отмяна, избиране на всичко, режим с една ръка и настройки. Щом се появят
  предложения, те заемат мястото им.

Details:

- Bottom of the keyboard (Android 16): Taen no longer hides the system's keyboard bar. 2.0.9 hid it whenever there was another language or keyboard
  to switch to and left its height empty under the keys: on a Pixel 8 Pro display (1008 x 2244 px, measured on an emulator with that display) 225 px
  were blank between the bottom row and the bottom of the screen. The default height is now 115 % and the space under the keys 150 % (were 110 %
  and 100 %); on that display, with gesture and with 3-button navigation, the keyboard starts at y 1331 like the phone's own keyboard (2.0.9:
  1308) and the keys of the bottom row end at y 2050, with the number row at y 2057 (the phone's own keyboard: 2062). With the number row the rows
  are 134.8 px apart (the phone's own keyboard: 130.9 px on the phone, 132.75 px on the emulator). Android 15 and earlier, landscape and the
  floating keyboard keep the sizes of 2.0.9; one-handed mode keeps the height of the full keyboard; a height or space that you set yourself stays.
- The language key works as before: it switches between Taen's languages. The switch button in the system's bar goes to the next keyboard.
- Strip: "Auto show toolbar" (Settings > Toolbar) is now on by default and shows the toolbar keys whenever the strip has nothing else to show; the
  default toolbar is the seven keys above (they fit a 360 dp wide phone without scrolling). Incognito and the other keys of the former set can be
  added again under Settings > Toolbar > Toolbar keys; a set you changed yourself stays. Never in password fields, also when "Clipboard keys in
  password fields" is on: the toolbar has the Clipboard key, so there it neither opens by itself nor from the expand key (which is only the
  incognito sign there); a password field keeps the strip of 2.0.9. Number fields keep their paste, select all and clear all keys. The Paste chip
  shows in place of the toolbar keys.

## 2.0.9

- Android 16: the keys sit higher, about where the phone's own keyboard has them, because the keyboard now leaves free the room of the system bar
  it replaces. The keys keep their size.
- Better suggestions for messages: Bulgarian knows everyday words and fixes a word typed with и for й ("здравеи" becomes "здравей", not
  "здраве и"), and both languages suggest the next word far more often. A next-word model puts the words you often type first.
- Suggestions also show where an app asks for none (never in password fields); such fields learn like any other.
- Android 16: клавишите са по-високо, горе-долу където са на клавиатурата на телефона, защото клавиатурата оставя свободно мястото на системната
  лента, която заменя. Клавишите са със същия размер.
- По-добри предложения за съобщения: българският речник знае всекидневните думи и поправя дума, написана с "и" вместо "й" ("здравеи" става
  "здравей", а не "здраве и"), а двата езика много по-често предлагат следващата дума. Моделът за следваща дума слага първи думите, които често пишете.
- Предложения има и там, където приложението иска да няма (никога в полета за парола); такива полета учат като всички други.

Details:

- Size: the space under the keys is the height of the system's bar that Taen leaves out (48 dp, 108 px on a Pixel 8 Pro), read from the keyboard
  window; nothing is added where Taen does not replace the bar (Android 15 and earlier, or nothing to switch to) or the keyboard floats. Pixel 8 Pro
  (1008 x 2244 px, measured on an emulator with that display): the keyboard window is 936 px tall (2.0.8: 828 px, the phone's own keyboard: 913 px),
  the rows 132 px apart with the number row (the phone's own keyboard: 131 px). The default height (110 %) and space under the keys (100 %) are
  unchanged.
- Dictionaries: rebuilt by tools/build-dicts.sh from the same Leipzig word lists plus word and word-pair counts of film and series subtitles (OPUS
  OpenSubtitles2018); only words and pairs seen at least five times, no new words, vulgar words and slurs left out; no text is in the app. The
  about 270 most frequent everyday Bulgarian words get their conversational frequency (raising more of them made glide typing pick the wrong word
  more often). Measured the way the phone types (tools/typing-test.sh --eval: taps on the keys of a 1080 x 1920 phone go through the keyboard and
  its dictionary engine, and what the field holds after the space counts), on message sentences (80 per language, and 40 more written before the
  build, in brackets): the next word is among the first three after a space: Bulgarian 8.5 -> 22.5 % (5.7 -> 25.1 %), English 8.7 -> 30.3 %
  (7.7 -> 28.2 %). The Bulgarian strip after a space is no longer empty for lack of a word pair (was 6.2 %). The APK is about 2.3 MB larger
  (29.0 -> 31.4 MB). Licences and attribution: NOTICE.
- Typing: й counts as и with a mark, the way é counts as e, so a Bulgarian word typed with и for й (or й for и) is found and corrected. In Bulgarian
  a correction into several words now costs four times as much: thousands of Bulgarian dictionary words share the highest frequency, so a split
  into short words cost nothing and won ("здраве и", "ха и де"). Measured the same way on 150 everyday words per language (the words of the 40
  sentences written before the build in brackets), each tap a little off the centre of its key, 2.0.8 -> 2.0.9, Bulgarian phonetic: й typed as и
  fixed 8 -> 83 % (0 -> 100 %; the rest are typos that are words themselves, such as "мои"), и typed as й 3 -> 100 % (26 -> 71 %), one key next to
  the right one 9 -> 68 % (39 -> 58 %), a left-out space 40 -> 72 %, words typed right kept 100 % (98 %, as in 2.0.8). English: one key next to the
  right one unchanged (73 %, 58 %), a left-out space 58 -> 72 %.
- Suggestions: "Always show suggestions" (Settings > Text correction) is now on by default. Web text fields still follow the app's request unless you also
  turn off "Don’t always show suggestions for web edit fields". What may be learned in a field is decided as before: nothing in password, no-learning or incognito fields.
- Next-word model: nothing new is stored and no typing sample is kept; the learned words are the ones the keyboard already keeps (Settings > Privacy >
  Learning).

## 2.0.8

- Glide typing finds the word you meant more often: the first and the last point of a swipe now count for more, because the finger lands on the first
  letter and lifts on the last one. On generated swipes (no real swipes are measured) the first suggestion is right for 84.4 % of English words
  (was 79.6 %) and for 89.6 % (was 87.4 %) and 89.2 % (was 85.6 %) of Bulgarian words on the phonetic and the BDS layout.
- Stricter clipboard history: a copy is stored only if every field the keyboard starts in during the 1.5 seconds after the copy allows it, and the
  field at the end of that time too. An app that copied the moment its password field opened could get that copy stored, because Android can report
  a copy before the keyboard has started in the field; and a copy is not stored if the user moves on to a plain field within that time.
- Stricter when Android cannot say whether the phone was unlocked since it started: Taen counts it as locked. Before, the error could stop the keyboard.
- The library that hashes the PIN and the export password (Bouncy Castle) is updated from 1.81 to 1.87; the advisories listed for 1.81 concern parts of it
  that Taen does not include.

Details:

- Glide typing: the new cost is 0.5 * (d / (0.6 key))^2 for the first and again for the last touch point, d being its distance from the centre of the first
  or the last letter. The old gates (English 79.5 %, Bulgarian 70 %) are now English 80 % and Bulgarian 85 %.
- Clipboard history: a copy waits in memory (never written) for 1.5 seconds, or until you open the history; a screen lock or the end of the keyboard drops a
  waiting copy. A copy that the field does not allow when it arrives is not held at all. A waiting copy is dropped for good when the keyboard starts in a
  password, no-learning or incognito field, or with no editor at all, before the time is up.
- The licence text of ONNX Runtime (MIT) is now inside the app (assets/onnxruntime), next to those of the other bundled components.
- Voice typing keeps detecting the language from the speech: the speech model has no input for a language, so the keyboard language cannot be passed to it.

## 2.0.7

- Voice typing uses your words: a word that is not in the dictionary becomes the word of your personal dictionary or of Taen's learned words
  that matches it (the same letters, or one letter different), for example a name. Not in password, no-learning or incognito fields, and not
  while the phone is locked.
- Voice typing puts a capital at the start of a sentence where the field uses automatic capitals.
- Voice typing types while you speak: after each short pause the phrase you just said is typed, while the microphone keeps listening. Tap the
  voice key again (or release it when you hold it) to stop. A phrase is limited to 15 seconds and a recording to 60 seconds.
- The microphone also closes when you switch incognito mode with the toolbar key, and whenever the field you dictate into turns into a
  password field.
- Stricter when the list of incognito apps is lost: if the file that holds it is damaged or its key is lost, every app is incognito until you
  enter the list again or dismiss the notice that Settings > Privacy then shows. Before, the list was simply empty. A new install still starts
  with an empty list.

Details:

- Dictionary words are never changed by voice typing, and when two of your words match nothing is changed. Dictated text is still not learned.
- The last phrase is typed when you stop. The first phrase still waits until the model has loaded.

- When the keyboard starts while the phone is locked, an error of the key that needs an unlocked phone now always means "try again after the
  unlock": it never makes Taen start a new key or reset your settings, whatever error the phone reports. This covers only the key that needs an
  unlocked phone: if the other key (device-encrypted, used for the main settings) is really lost, Taen still starts a new one, also while the phone
  is locked, and those settings start again with the restrictive values.
- While the list of incognito apps is marked lost, the per-app language entries of the earlier format are deleted for good instead of being moved.
  They are not sensitive, and the change is restrictive.

## 2.0.6

- Renamed: "Personalized suggestions" (Text correction) is now "Learn from my typing" and sits in Settings > Privacy > Learning. It is still on by
  default and still switches learning on and off.
- New: "Learned words" shows the words Taen has learned, per language. Remove a word, and restore it from the removed words.
- New: "Forget learned data" deletes the learned and the removed words of every language at once. Your personal dictionary is kept; the new "Clear
  personal dictionary" empties it.
- The words you remove from the suggestions are now stored encrypted, like the learned words. The plain list of earlier versions is moved in.
- Stricter when something cannot be read: if Taen cannot read its settings or its list of apps without learning (a temporary storage or key error), it
  treats every field as private and learns nothing until it can read them again. If the settings file is damaged or its key is lost, the settings start
  again with incognito on and learning, voice typing and the clipboard history off, and you turn them back on yourself; a damaged list of apps without
  learning is deleted and must be entered again. A lock state that cannot be read counts as locked.

Details of the learning controls:

- The learned-words list is part of the settings: the app lock guards it if you set one, and screenshots and screen recordings of it are blocked. While the phone is locked it shows nothing
  and nothing can be removed, restored or deleted.
- Nothing is learned in password, no-learning or incognito fields or while the phone is locked, as before. Adding often typed words to the personal
  dictionary stays off by default.
- The plain list of removed words of an earlier version is moved into the encrypted store at the first unlock after the update: the encrypted copy is
  written and read back first, and the plain file is deleted only then. An older backup that has it is imported into the encrypted store too.

## 2.0.5

- New: while you press a key on the toolbar or a pinned key, a small label above it shows the key's name and what a long press does, for example "Copy ·
  hold: Cut". It goes away when you lift your finger; the keys work as before. It is also in the clipboard panel's toolbar. Setting: "Show toolbar key
  names" (Settings > Toolbar, on by default). English and Bulgarian help included.

Details of the key labels:

- The names are the ones the keys already had (their accessibility names and their names in the toolbar settings). The label is part of the keyboard's own
  window, like the preview of a letter key; it adds no window, permission or storage. It holds only the fixed names of the keys, never text you typed or
  copied, and it is not shown while the device or the screen is locked. With "Pin toolbar key on long press" on, a key in the open toolbar says that a
  long press pins or unpins it.

## 2.0.4

- New: after you copy text, a Paste button appears first on the suggestion strip, next to the word suggestions. Tap it to paste. It shows none of the
  copied text, and goes away when you use it or after a minute. It stays when you open a field in another app, so you can copy in one app and paste in
  another. It also works in password fields. Setting: "Suggest Paste after copying" (Settings > Text correction, on by default). English and
  Bulgarian help included.

Details of the Paste button:

- The button is offered after a copy of text made while Taen is running. It is not offered while the device or the screen is locked, and a lock removes it.
  Taen reads the clipboard only when you tap the button, with the same paste as the paste key (a number field takes what it accepts). Nothing of the
  clip is stored or logged, and the button adds nothing to the clipboard history. A clip marked sensitive gets the button too, because it shows no text.
- "Clipboard keys in password fields" still decides the clipboard history keys and panel there; the Paste button has its own setting.

## 2.0.3

- New: Vim mode (Settings > Preferences, off by default). An Esc key on the suggestion strip opens Normal mode, with motions, operators, text
  objects, registers, macros, search and a command line. Not available in password fields or while the device is locked.
- Help: a manual for every setting and for Vim mode, with examples and lessons, under Settings › Help.
- Word suggestions come back after you used the toolbar: "Auto hide toolbar" is now on by default, so the toolbar closes and the suggestion strip returns as soon
  as there is a suggestion. A choice you made in Toolbar settings is kept.
- Fixed: the keyboard could crash when the system stopped it, because a background step of the next-word model was started after its thread had ended.
- Fixed: a field that opened right after you unlocked the phone kept treating it as locked (no learned or personal words) until you moved to another
  field. The keyboard now reads the field again when the lock ends.
- New: the first time you open Taen's settings after an update, a box like this one shows what is new in that version, once.

Details of the Vim mode:

- New: Vim mode (Settings > Preferences, off by default). With it on, an Esc key appears on the suggestion strip. One tap opens
  Normal mode with its own keys (the Normal layout has more on long press): move with h l w b e W B E 0 ^ $ gg G f F t T ; , % { } ( ),
  type a count first (3w), and use d, c, y with a motion, a text object (iw aw, ip ap, quotes, brackets over several lines, with counts) or twice
  (dd, cc, yy), x X D C s S r R, J gJ, ~ and g~ gu gU, > and < (a tab or four spaces: a setting), Ctrl-A and Ctrl-X on numbers, p P, u and
  Ctrl-R (the undo and redo of the keyboard), v V and Ctrl-V (a block, shown as its span in the field) with d c y x r I A and more, gv, gi,
  i a I A o O and c commands (they give you the normal keyboard back; Esc returns), and in insert mode Ctrl-R (a register), Ctrl-W, Ctrl-U,
  Ctrl-H and Ctrl-O through the Ctrl key.
- Also new: `.` repeats the last change (with a count); macros (q and a letter to record, q to stop, @ and a letter, @@, with counts; at most
  2 000 keys; a macro, a repeat or a command line has one budget of 20 000 keys, 100 000 steps and 2.5 seconds, and no command builds text
  over 20 000 characters; macros, :normal, @:, @@ and . can call one another at most 10 levels deep: at a limit nothing is changed); registers `"a` to `"z` (A to Z add), `"0` to `"9`, `"-`, `"_`, `".`, `"/`, `":`, and `"+` and `"*`
  for the system clipboard through the copy and paste keys' own code; marks (m, ', `, '' and the last selection and change); search (/ ? n N *
  # g* g#, with offsets, and the usual patterns: . * \+ \= ^ $ \< \> [ ] \( \) \| \c \C) that cannot hang the keyboard; and a command line
  on the strip with ranges and :s :d :y :pu :m :t :co :j :> :< :normal :g :v :reg :marks :undo :redo (:w and :q say that a keyboard cannot
  save or quit). A command, a macro or a command line that changes text is one change. Screen commands (H M L, scrolling, zz) are not offered.
  A line above the keys shows the mode, what you typed so far, a recording and the command line. English and Bulgarian.
- Vim mode is not available in password fields or while the device is locked. What it remembers (registers, macros, the repeat, marks,
  searches, the command line history) is in memory only and is kept only where clipboard history may keep a copy; it is forgotten when the
  screen locks, at a wipe and whenever Vim mode is off (also after a restored backup); where it may keep nothing it is asked again at every
  write, and an insert during which incognito was switched on, or the field changed, keeps nothing at all (not its repeat, its macro or its last inserted text). The command line text never goes into the field and is never learned
  or suggested; :reg and :marks show their list in the line above the keys, never in a pop-up message; a command line that Vim mode does
  not understand is refused, not run in part. If an app does not share its text, or changes it while a command runs, the command does nothing and says so;
  only cursor motions then work, as cursor keys.
- Not in this version: sentence text objects (is as), `\n` and `\v` in patterns, back references, the `c` flag of :s, Vim
  scripts, `ge`, and undo inside a macro.

## 2.0.2

- Bulgarian and other languages: names (Джеймс) and abbreviations (САЩ, ЦСКА) that no word list contains are no longer underlined in red by Taen's
  spell checker, unless the dictionary has a close word that it suggests instead. In a Wikipedia text, 2 in 3 of the Bulgarian words that the dictionary lacks
  are such names and abbreviations. A misspelled lowercase word is still underlined, and a language without a dictionary is not underlined at all.
- New setting Privacy > Clipboard keys in password fields (off by default). When it is on, password and number password fields get the paste, select all
  and clear all keys and your pinned keys like other fields. A copy made in a password field is marked sensitive: Android hides its preview, and Taen
  never stores, suggests or logs it. "Suggest clipboard content" no longer offers any clip marked sensitive, from Taen or another app, not even as stars.
- The keyboard is 10 percent taller in portrait by default, so that letters are easier to hit. A height you set yourself is kept; set 100 percent
  under Appearance to go back.
- Fixed: a clip copied in a password field before the keyboard restarted could be taken into the clipboard history some seconds after the restart.
  A clip that was on the clipboard before the keyboard started is now never stored.
- Setting a trigger word: the dialog's OK button could end up behind the taller keyboard; the text area of the dialog now scrolls.
- make sign now signs without asking for the keystore password: run make keystore-pass once to keep it in your desktop keyring or in a private file.
## 2.0.1

- New Quick Settings tile "Switch keyboard": it opens the system keyboard picker, after the unlock when the phone is locked.
  Add it from the Quick Settings edit screen. It needs no permission and stores nothing.
- A note in About and in the setup guide (English and Bulgarian): some banking apps start only with a system keyboard because of
  their app shielding, which Taen cannot bypass; use the tile to switch.
- The About text now describes Taen: a private offline keyboard based on HeliBoard and AOSP.

## 2.0.0

- Next-word suggestions from optional on-device models, voice typing, pictures, profiles and templates, optional downloads,
  cursor navigation and several cursors, the Android 16 keyboard switcher. See `README.md` and `PRIVACY.md`.
