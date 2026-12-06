# Features

| | Android | Web |
|---|---|---|
| Notes, links (clickable), files | yes | yes |
| Add from other apps | *Share to Scratch Pad* (text, one or several files) | paste and drag-and-drop |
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
