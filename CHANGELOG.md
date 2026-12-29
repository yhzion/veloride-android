# Changelog

## 0.4.2

- When you correct yourself while Joy is at work, as with "아니, 8시", he drops what you corrected instead of reading both. What you add is put beside the rest, and what he has done already isn't done twice. What he has made and you no longer want, he takes back, or tells you if only you can delete it.
- Joy tells buttons with the same name apart by what stands beside them, such as "담기" in each row of a list. Where nothing beside them is clearly theirs, he goes by their order as before.
- Joy decides on nothing new while he is still understanding what you just said. Presses that he had already begun may still be carried out.
- Joy shakes his head when he heard something but didn't take it for a request.
- Joy opens cards that show a price and uses filters such as "포장주문". Where a button tells of a price or an order, the model has to find first that it only shows or chooses something. What pays, orders or sends is still left to you, and now so is the enter key where it sends a message.
- After the screen was turned, Joy could stop seeing it until it was turned again. He goes on now.
- Asked to close an app, as with "벨로 꺼 줘", Joy no longer opens it.

## 0.4.1

- Joy presses like a finger. Buttons that only listen for touches, as in maps, now react to him.
- Joy reads what is in a sheet, a menu or a pop-up on top of an app. He also hits buttons far more often that an app does not report to Android, because the model gets a larger picture.
- Something that moves elsewhere on the screen, such as a map that turns, no longer keeps Joy from pressing. When the whole picture was moving already, that it moves is no longer taken for a sign that a press worked.
- Right before he presses a button by its name, Joy checks that it is still there and that nothing lies on top of it. When a press did nothing, he tries the other way that Android has.
- Joy tells what a press did from what goes on by itself, such as a compass or a clock, and remembers what was at a point that he pressed. What he reads as "pay" or "send" he leaves to you, also when only the picture shows it.
- If the screen can't be read right after a press, Joy looks again instead of taking it for a failure and pressing twice.
- Joy takes up to three minutes for a request instead of one and a half, because looking at larger pictures takes longer.
- Sums of money may have spaces in them, such as 1만 2천 3백 원 or 3 만 원. When you name two sums, such as 1만 2만 원, Joy no longer adds them up.
- If Tailscale couldn't start, Veloride tries again when you start a session or ask for something. You no longer have to log in again first.

## 0.4.0

- Starting a voice session now asks Android to share the entire screen, including the notification shade. Stopping the share also stops Joy.
- To pause whatever is playing, Joy opens the notification shade if needed, uses the player's pause control, and checks the result.
- If Android reports active music and echo cancellation is unavailable, Joy holds speech recognition until playback stops.
- Requests sent by other programs now require an idle, already-approved screen-sharing session.

## 0.3.5

- Joy checks the current result before finishing a task and no longer saves or replays sequences of taps.
- Music can be paused through Android's notification controls. Joy checks the player before saying a playback request is done and distinguishes a request to pause music from a request to stop Joy.
- Joy tries other ways when the same gesture keeps getting nowhere and checks likely apps for saved information before asking for it.

## 0.3.4

- When you ask only to open an app, Joy looks it up among installed apps instead of tapping a similar icon. He asks when the name is unclear and leaves the app as you had it.

## 0.3.3

- The server address and API key no longer request password manager suggestions, including those above the keyboard. You can still type or paste both values.

## 0.3.2

- Joy carries on when something else is heard. Announcements, videos and other people no longer end your request or start a new one, and Android’s echo cancellation keeps the phone’s own sound out of the microphone. Correct him while he works, or say “stop”.
- Asked to open an app, Joy opens it and stops, also when its name was misheard. If no app has that name, he asks which one you mean.
- “One more” is one press. What you say shortly after a request builds on it: “at eight as well”, “no, to work”.
- Advertisements and notices that cover an app are closed, and your request goes on. Joy never gets past one by accepting terms, discarding a draft or sliding to pay, and asks when several people or accounts fit.
- There is one Joy on the screen. He stays while a message is shown, and always travels to where he goes, also when you fold the phone.
- Sessions look like Joyride’s again: “Connecting...”, then “Let’s ride!”. Choose **••• → Session limit** (60 minutes unless you change it), and **••• → Mute microphone** during a session. When a session is cut short, Veloride tells you why.
- Times, sums of money and calculations are entered correctly on keypads, such as a timer for an hour and a half or 3천만 원.
- To find out why a request went wrong, read the record that stays on the phone. The README tells how.

## 0.3.1

- Veloride has its own icon on the home screen: a pearl pointer on a warm coral background. It no longer looks the same as Joyride.

## 0.3.0

- Tap **Start** and say what you want done. Joy listens until you tap **Stop**, lock the screen or say nothing for three minutes. Speech is recognized on your own computer.
- Joy no longer gives up when something isn’t where he looked first. He tries other places for up to 90 seconds, tells you where he looked if he finds nothing, and remembers the way for next time.
- Get new versions in the app. It checks when you open it and in the background, and shows an update on Home, in the **•••** menu and as a notification.
- Text requests now come only through the interface for other programs, which also tells how a request ended and can stop it.
- Password managers no longer offer to fill in the server address and API key.

## 0.2.0

- Log in with Tailscale during setup or from the **•••** menu. The app joins your tailnet as its own device and doesn’t need the Tailscale app.
- Choose a model on your own OpenCodeX server. ChatGPT sign-in and Skydive are gone, and so is voice input for now: type the request, or send it over adb.
- Ways that worked are remembered and repeated without asking the model.
- The app is now called Veloride and installs next to Joyride. Settings and logins aren’t carried over.

## 0.1.27

- Install the same APK on 32-bit and 64-bit ARM phones running Android 13 or later.
- Pens and captions now use Skydive’s desktop color palette. Orange and pink no longer appear blue.

## 0.1.26

- Choose **••• → Mute microphone** while connecting or during a session. Screen sharing and control continue while muted.
- Show “Skydive usage limit reached” when the service reports a usage limit.
- Fix a disconnect that could happen when the video encoder delivered two frames in the same millisecond.

## 0.1.25

- Switch ChatGPT accounts or workspaces from the **•••** menu. Joyride now sends
  the selected workspace ID when starting a Skydive session, if available.

- Show an English Galaxy walkthrough only in the existing help video area after returning
  from Accessibility with the service off. Keep Joy and the app icons on the introduction
  and retry screens. Allow a direct return to Accessibility if no restriction warning appeared.
- Label debug builds **Joyride Dev** and their accessibility service **Joyride Controls (Dev)**.
- Match the Galaxy menu icons, adjacent rows and spacing to Android 13–17 examples.
  Scroll to Installed apps and center the animated highlight on each target.
