# Features

| | Android | Web |
|---|---|---|
| Notes, links (clickable), files | yes | yes |
| Add from other apps | *Share to Dov Scratchpad* (text, one or several files) | paste and drag-and-drop |
| Photos | built-in camera (front or back), crop, Full / Medium / Low resolution | paste or attach |
| Location | sends coordinates and a maps link | |
| Edit | long press → *Edit…*: text, or a file's name and note | *edit* under a message (Ctrl+Enter saves) |
| Voice message | microphone icon in the attach row: records AAC (.m4a) with pause and resume, Send posts it as audio | |
| Search | search icon in the top bar | search box in the header |
| Image actions | long press: copy image, save as, share, delete | *Image ▾* menu: copy, download, delete |
| Media player | video: full-screen player; audio: inline player (play/pause, seek bar) | built-in `<video>` / `<audio>` controls |
| Image viewer | full screen: swipe between images, pinch / double-tap zoom | opens in a new tab |
| Refresh | pull down at the top of the list (updates normally arrive live) | automatic |

## Taking a photo (Android)

The paperclip opens a row of icons: document, camera, location. The camera screen has a switch
button for the front and back cameras. After the shot you can pinch-zoom the picture to check it,
tap **↻** to turn it a quarter turn clockwise (for a shot taken sideways with auto-rotate off), then
tap **Crop** to drag a crop rectangle and **Done** to apply it. Choose **Full** (the original;
untouched if you did not crop), **Medium** (longest side 1600 px) or **Low** (800 px), each shown
with its real size, an optional searchable note, and **Send**. Only the cropped part is decoded, so
even a 50 MP photo is handled in bounded memory. The result is a plain JPEG with the rotation baked in.

## Location (Android)

Sends a message like `📍 32.085300, 34.781800 (±12 m)` with an `https://maps.google.com/?q=…`
link. It uses the system location service directly (no Google Play services) and works with
approximate location only. To use another map, change `Locator.message`.

## Formatting

Message text is Markdown, in both apps: `# headers` (1-6), `**bold**`, `*italic*` or `_italic_`,
`~~strikethrough~~`, `++underline++`, lists with `- `, `* ` or `+ `, numbered lists (`1. `),
`` `inline code` `` and preformatted blocks fenced with three backticks (or on one line: three
backticks, text, three backticks). A backslash escapes a marker (`\*`). Every line, header and list
item keeps its own text direction, so Hebrew and English still mix correctly.

## Copying a message

The clipboard gets both forms: the formatted text (HTML) for targets that understand it, such as
mail or a document editor, and the Markdown source as plain text for targets that only take text,
such as a terminal or code editor. A message without any formatting is copied as plain text only.

## Search

Matches message text, captions and file names. It ignores case, accents and Hebrew niqqud, and
every word has to match, in any order. While a search is active, the Android image viewer pages
through the matching images only.

## Encrypted messages

Like `org-encrypt-entry` in Emacs, a message can be encrypted so that only your devices can read it.

* **Password.** Set one *encryption password* in the settings (Android: ⚙, web: 🔑) and use the same one on every
  device. It is stored on the device only, never sent to the server.
* **New message.** Tap the 🔓 next to the send button to turn it into 🔒; messages sent while it is on are encrypted.
* **Existing message.** Long-press it (Android) or use the ⋮ menu beside it (web): *Encrypt*, *Remove encryption*, *Hide*. Or *Edit* it and tick or untick **Encrypt**.
* **Hidden until you ask.** An encrypted message shows the placeholder *🔒 «encrypted»*; tap (click) it to reveal
  the text. Revealed messages are hidden again when the app goes to the background (or the web page is hidden).
  On the web and desktop, **Ctrl+Shift+L** (or *Hide all decrypted* in the 🔑 dialog, or the desktop tray menu) hides
  everything revealed at once.
  Hidden messages are not found by search. The server and its backups only hold the ciphertext.
* **Lost or changed password.** Messages encrypted with the old password show as *🔒 «encrypted»* with no way to reveal them, and cannot be
  read or edited (they can still be deleted). Setting the old password again unlocks them.
* **What is encrypted:** the text of a message, and **images and documents** (contents, name, type and note). The
  server only sees an opaque file called "encrypted". Voice messages, audio and video cannot be encrypted yet.
* **Encrypted images and documents.** With 🔒 on, attachments you add are encrypted. For an existing image or
  document use *Encrypt 🔒* / *Remove encryption* (Android: long-press; web: the button under it). That makes a
  new message with the same date and deletes the old one, so other devices see one disappear and one appear, and
  old backups keep the unencrypted file. An encrypted image shows as a **blurred preview**; tap (click) it to reveal,
  and *Hide* puts the blur back. Documents show *🔒 «encrypted file»* until revealed. Encrypted files can be at most
  32 MB for now (they are handled in memory).
* **Copies on the device.** Decrypted copies (for viewing, opening or sharing) are kept only in the app's cache and are
  deleted when the app locks or restarts. Downloaded files are encrypted at rest in the cache. Anything you *Share*,
  *Open* or *Save as* of course leaves the app unencrypted.
* **Offline.** `web-app/tools/sp-decrypt.py` decrypts a message from its text and the password
  (needs `pip install cryptography`).

There is no way to recover a message without its password.

### Fingerprint unlock (Android)

In the settings, tick **Unlock with fingerprint** (it appears when the phone has a fingerprint or screen lock).
The password is then no longer stored in the clear: it is kept encrypted by a key in the phone's secure
hardware that needs your fingerprint (or, from Android 11, the screen lock) every time it is used.

* 🔒 messages stay locked until you tap one ("tap to unlock"; it is then revealed too) or the 🔓 button, and the fingerprint prompt opens.
* The app locks again after 5 minutes in the background, and whenever it is restarted.
* The password itself is unchanged, so the web app and other phones work as before; the fingerprint only brings
  the password back on this phone. To use it elsewhere or offline you still need the password.
* If you add a fingerprint to the phone, the key is invalidated and you enter the password once more.
