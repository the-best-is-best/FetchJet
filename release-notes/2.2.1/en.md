## What's new in 2.2.1

**Compress audio**
- **New:** a **15 MB** choice for files bigger than 15 MB: FetchJet works out the settings that make the file fit. When it can't (the format, a length that can't be read, or audio that is too long), it tells you why.
- **New:** **Sound quality** shows what to expect, from Excellent to Weak.

**Downloads**
- **The quality you chose:** when a site refused the file of the chosen quality, FetchJet could download the highest quality instead, a much bigger file. It now takes the same quality or a lower one. This works when the site's name for the format includes the height.
- **Videos with separate sound (streams):** when a stream keeps its sound apart from the picture, FetchJet downloads both and joins them into one video.
- **Player pages:** when a player link carries the stream's address inside it, FetchJet can use that stream if the page itself gives no video.
- **File not found:** a finished download whose file is no longer there is now marked in the list.
- **Browser extension:** the parts of a stream (each quality, and the sound) are no longer listed as separate videos.
- **New download:** when you add a download, the list now scrolls to it.
- **File names:** names in Arabic, Chinese and other languages are now read correctly from the link.
- **File safety:** FetchJet checks that each part the server sends is the part it asked for, so a wrong answer can't damage the file.
- **Streams in sections:** streams made of several sections (for example with a break) are now joined with the right timing.
- **Windows, macOS and Linux:** when the video tool can't find a site's address ("Could not resolve host"), FetchJet now finds it for the tool.
- **Portrait videos:** the quality is now named by the short side: a 720x1280 video shows as 720p, not 1080p.

**Player**
- **Continue watching:** videos and audio start again where you stopped.
- **Play in background (Android, iPhone and iPad):** a new button in the player keeps the sound playing when you leave the app or lock the screen. It is off until you turn it on, and hidden files always stop.

**TikTok**
- **New:** **photo posts**: paste the link of a photo post to download its pictures and its music.
- **Videos:** FetchJet's own faster download is no longer refused.
- **TikTok Lite:** from the shared text, only the video link is kept, not the invitation link.

**Android**
- **Android 7:** fixed errors that stopped video downloads or closed the app.
- **Torrent files:** you can now share a .torrent file from another app to FetchJet.
- Reading or downloading a video could sometimes stay stuck and never finish. Fixed.
- The app is smaller.

**Scheduling**
- **Android:** the time fields have a clearer layout.
- **iPhone and iPad:** **At a time…** has hour and minute fields with AM / PM, instead of the system time picker.
- The start time line (today, tomorrow, in a few days) is now in your language.

**Arabic and Persian**
- **Windows, macOS and Linux:** the ends of letters and the dots under them are no longer cut off.
- File types such as ".torrent" keep the dot on the correct side.
- Text in input fields sits on the right, while links and folder paths keep their own order.

**Fixes**
- **Hidden:** showing or hiding a file again right after changing it could delete the file. It stays safe now.
- **Android:** the address field of the in-app browser matches the other fields.
