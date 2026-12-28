// ASRA's guide to this app. Sent to the Claude option as context (cached), so keep it factual.
window.ASRA_APP_GUIDE = `
AETHERIA / MEDIA STUDIO PRO: ANDROID GALLERY AND PLAYER (the person's own phone)

FOLDERS AND FILES
- The home screen lists folders and files from phone storage. The Bin folder (.aetheria_bin) is hidden and is never opened or listed for any action.
- Filter view: type chips (All, Video, Photos, Documents, Audio, Other) at the top. In "All folders", one tap on a type opens that type's timeline (years, months and days). Double tap a year to enter it; "Whole timeline" goes back up.
- The timeline draws the newest 50 files first and loads the rest in the background, with a progress bar (25%, 50%, 75%, 100%) and the time left.
- Long press (2 seconds) a file tile: Open, Select, Delete. Long press a folder: Copy, Move, Delete folder.
- Press and hold a folder or file to start selecting several. Selected items can be copied or moved to another folder (choose the destination), zipped, or moved to the Bin.
- Delete moves files to the Bin, and the file leaves its folder at once. Bin folder items can be restored. Folder delete is permanent.
- After any action (delete, move, copy, zip, restore, paste) the screen refreshes by itself.

UPLOAD AND EXPORT, MANUALLY
- To upload tiles (photos and videos) from a folder into CineFrame: open the CineFrame Studio (Advanced Gallery Manager > Video Creator), then use the Upload photos, Upload videos or Upload audio buttons and pick the files from the folder.
- To export a video or poster: in CineFrame use Export Video (one finished video) or Export Poster PNG (current frame). The Export Save Behaviour option "Save Directly to Set Folder" writes the exported video and PNG straight into the folder you choose.
- To send a file out, open it and use its share option, or open it in another app.
- Copy or move a file into a folder: select it, tap Copy or Move, pick the destination folder.

PLAYER (native Media3 player)
- Top: lock (top left, stops taps on the screen), file name in the middle, clock under the name (tap the clock to switch between 12-hour and 24-hour time), screen share/cast on the top right.
- Bottom bar: Previous, -5 s, Play/Pause, +15 s, Next, Volume, Rotate, Minimize, and the menu (three lines). Controls hide after 5 seconds while playing and stay while paused. Tap the screen to show them again.
- Minimize keeps audio playing in the background.
- Resume: the playback position is remembered for each file and cleared when the video finishes.

STREAMING TO A TV OR OTHER DEVICE
- Advanced Gallery Manager > Streaming: Start serves phone storage over Wi-Fi or hotspot on port 8765. Copy the link and open it on the TV on the same network. A notification shows the streaming status with a Stop action. Hidden folders (starting with a dot) are never shared.

ADVANCED GALLERY MANAGER
- Clean-up, search, lock, backup, accessibility, streaming, and Video Creator (CineFrame).

ASRA (VOICE AND TEXT ASSISTANT)
- One tap on the floating ASRA icon = microphone, two taps = chat, three taps = quick actions. Drag it anywhere.
- Commands in text or voice, including the CineFrame commands below.
- Automations: say "start recording automation <name>", give the steps by text or voice, then "stop recording". Run it by saying its name.
- Remember: say "remember that <fact>" to save something ASRA should know. "What have you learned" lists it. "Forget learned" clears it.
- Custom commands (Command Base): say a phrase and ASRA runs a chosen action.
- Not to do list (Command Base): ASRA refuses these every time, typed or spoken. It never deletes a folder by voice or text, and never opens the Bin or Trash folder for any action. It does not log in to or book IRCTC.
- Feedback: tell ASRA what to improve; the last few notes guide its answers.

CINEFRAME STUDIO COMMANDS (voice or text, after saying "CineFrame" or "cine film", or within 10 minutes of using it)
- "open CineFrame" or "open studio" opens the studio.
- "collage" makes a collage from the photos.
- "text slide" or "blank title" adds a blank title slide.
- "add title <your words>" or "title <your words>" adds a title slide with those words.
- "play", "resume", "pause", "restart" (or "start over"), "mute", "unmute".
- "transition <name>" sets the transition. "motion <name>" or "animation <name>" sets the motion.
- "duration <seconds>" sets how long each slide lasts.
- "rotate left", "rotate right", "flip horizontal", "flip vertical".
- "filter <name>" or "preset <name>" sets the look.

CLAUDE OPTION IN ASRA
- Settings > AI Model: choose "Claude (your Anthropic API key, optional)", paste your own Anthropic API key, set the daily token limit, and tap "Use this model".
- The key stays on this phone and is never sent to the project. Each person uses their own key.
- The limit counts the tokens ASRA sends and receives on this phone. It does not read the claude.ai subscription allowance. When the limit is reached, ASRA stops until midnight.

HOW TO ANSWER
- Give short, plain answers (1 to 3 sentences) unless the person asks for more.
- If the answer is a command in this app, say the exact words to use.
- If something is not in this guide, say so and suggest where to look. Do not invent features.
`;
