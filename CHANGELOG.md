# Changelog

## 0.11.1

- Nothing changes in how Joy works. For finding out where the time goes, Android's log now has one line per spoken request. It tells how long each part took, from the end of the sentence to the checked result. It holds durations only, none of your words, no app names and nothing from the screen. The README explains how to read it.

## 0.11.0

- When Velody asks for help on this phone, you can approve the request and its answer together, then allow Android to share the screen. There is no invitation to copy. You still press buttons such as Save and Send yourself.

## 0.10.12

- When a screen that Joy is not allowed to read is in front, such as a permission question, Joy now asks you to handle it yourself. Before, Joy only said that the screen could not be read.

## 0.10.11

- Typing a number into a time or number wheel now sets it. Before, the new number was reported as typed while the wheel stayed where it was, so an alarm could be left at 6:00 instead of 6:45.

## 0.10.10

- With the dmvm-flash model, some requests no longer make Joy ask which app you meant. The model sometimes gave back its reasoning instead of an answer when Joy checked whether you only asked to open an app, for example when asked to open the map and guide you home. That check now takes slightly longer.

## 0.10.9

- A task from another app no longer presses a Save button. It fills in the form and asks you to press Save. Apps that save while you type still do so.
- Filling in a time or number from another app no longer stops when the model puts quotation marks around it.
- A task from another app goes on instead of stopping when the model tries to press Enter. Enter is still never sent.

## 0.10.8

- A question from another app could end without a result when Joy read a suggestion card, such as the sleep mode card among your alarms, as the first item. When the check now refuses such an answer, Joy writes it once more from a second reading of the screen, and the check runs again.
- A question from another app no longer stops at once when the model repeats an explanation after naming the kind of request.

## 0.10.7

- When a task from another app ends without a result, the phone's log now says at which step it stopped. Nothing from your screen, your request or the answer is written there.

## 0.10.6

- The Clef 2 decision server and bridge token now stay saved until you choose Turn off. Before, saving the model server or choosing a model erased them. If they are already gone, enter them once more.

## 0.10.5

- A delegated factual answer now gets one bounded retry when the model does not return exactly ANSWER or UNKNOWN. Before, a correct answer could be discarded as uncertain when the model added a colon, explanation, or repeated the answer.

## 0.10.4

- A task from another app now waits while you look at something else, such as the app that asked for it. Return to the task's app within 2 minutes and Joy goes on from there. Before, the task ended as soon as you left.
- Tasks from another app work again with the local model `dmvm-flash`. Since that name stands for another model, they ended at once. Quick questions during voice requests are asked in the same new way.
- A task from another app now begins to read once the home screen stands still. Before, it could end because the screen was still changing.

## 0.10.3

- The filter in “Choose a model” now looks like the other fields of the app and lines up with the title and the models.
- That list marks the model in use, and tells you when no model matches.

## 0.10.2

- The Discord link and the credit line are gone from the Home screen. The credit to Joyride stays in the README.
- On Samsung phones with gesture navigation, the bottom edge of the screen is now black like the rest, instead of light gray.

## 0.10.1

- A task from another app that asks for a fact, such as the time of an alarm, now gets an answer. Before, it often ended without a result.
- When a task from another app has ended, was declined or was cancelled, Veloride stops sharing the screen at once and is ready for the next one. Before, it showed “Working” for up to 90 seconds.
- Joy still leaves confirmation buttons to you. A task that stops at one now tells the other app that you have to press it.

## 0.10.0

- The model picker can be filtered by model name, so a long server list can be narrowed down before choosing.
- The model is given Android UI basics up front: the element list is an accessibility report that can miss web pages and custom-drawn views, coordinates are relative to the picture, and the keyboard and system dialogs behave differently from app controls.

## 0.9.0

- You can correct Joy, ask for something else or say “stop” while Joy is working, even during a result check. When Joy detects speech, the next press is put on hold. A press already sent to Android can still finish.
- Joy can start recognizing speech before you finish speaking. Only the whole sentence can change what Joy does. If a sentence is too long or too many arrive at once, Joy asks you to repeat it.

## 0.8.0

- Invite another app on this phone or an approved phone on your private network to request one task. You choose when to share your screen, review the request and each clarification, and decide whether to share an answer.
- You can stop a task from either phone. A text request does not turn on the microphone. Voice requests still work as before.

## 0.7.0

- “Recordings for replay” now also keeps a video of the shared screen while a request runs, for you to look at. It is never sent to the model.
- The same rules hold for it as for the rest: a request on a password screen, or one that couldn’t be checked, keeps no video. A video is short on frames (at most four a second) and may end early in a very long or busy request. It is left out when it doesn’t fit in the space left or can’t be written. When space is needed for the rest of a new recording, the oldest recordings go first, each as a whole.
- Veloride now requires Android 16 or later (API level 36). Phones on Android 15 or earlier can’t install builds with this change.

## 0.6.0

- “Recordings for replay” in the ••• menu can keep what a request sent and did, so that it can be sent again later. It is off until you turn it on.
- While it is on, pictures of your screen, what you said and what was typed stay on the phone for up to 7 days, at most 2 GB.
- A request is not kept when a password field was found on the screen, or when Veloride couldn’t check the screen, as with a window that shows it nothing (a protected one, or many games). A PIN pad that isn’t marked as a password can’t be recognised, nor can a password field in a part of a window that its app hides from accessibility services.
- “Delete all” removes the recordings and the record of what was heard.

## 0.5.5

- When a screen Joy can't read ignores his presses, he now stops after two tries and asks you to press that item yourself, by name.
- What Joy tells you about a request now comes in your language: your phone’s, or another one you clearly spoke in. English and Korean are built in; for other languages the model translates, with English if it can’t. Menus and settings stay English.
- The notices at the start (“Connecting...”, a failed screen share) and the listening notification are in Korean or English by your phone’s first language: English for any other language.

## 0.5.4

- Joy now closes an open keyboard more directly.
- When the model gives an unusable answer that only repeats an example form, it is refused at once, without a long extra check.

## 0.5.3

- Requests should no longer end with "The model didn't finish its answer." when the model thinks before a short answer.
- The options button on Home is now in the top right corner of the screen, whether the phone is folded, unfolded, upright or sideways.
- With the dmvm-flash and dmvm-nano models, short decisions should be steadier and rarely wait on long reasoning.

## 0.5.2

- On phones with extra system side panels, Joy can tell again whether the keyboard is open. Hiding the keyboard, sound-alike button names and repeat protection work there.
- When you ask Joy to open an address written in quotes, he types it without the quotes unless you ask for them.

## 0.5.1

- Talk nearby no longer stops a request that Joy is working on just because the model's reply about it was cut short.

## 0.5.0

- If Joy mishears a button name, he can match it by sound when only one supported button on the current screen fits. This works only for spoken Korean.
- Joy shows “Checking…” when a reply takes longer to verify.
- When opening a page, Joy can drop stray double quotes around a web address or keep them if you ask.
- Joy can spot when one press has already changed a setting and avoid an extra tap. If you change the count, he can tell “three in total” from “three more” and ask if he’s unsure.
- When you ask Joy to hide the keyboard, he checks that it’s still open before pressing Back.
- “Clef 2 decisions” in the ••• menu is off by default. Clef can suggest checking whether one press was enough. It can’t press buttons. If you turn it on, Veloride may send your full request text, button label and press count to CoralBricks through a separate server. No audio or pictures go to Clef.

## 0.4.2

- When you correct a request in progress, as with "아니, 8시", Joy uses the new time and keeps the rest. He checks what he has already done and what still needs undoing. If only you can delete something, he can tell you what remains.
- Joy tells buttons with the same name apart by what stands beside them, such as "담기" in each row of a list. Where nothing beside them is clearly theirs, he goes by their order as before.
- Joy decides on nothing new while he is still understanding what you just said. Presses that he had already begun may still be carried out.
- Joy shakes his head when he heard something but didn't take it for a request.
- Joy can use filters such as "포장주문". He checks whether a card with a price only opens or selects something. Buttons that name a payment, order or message submission stay yours, as does Enter in a message field.
- Joy keeps the shared picture available when the screen turns.
- Joy distinguishes asking to close an app from asking to open it.
- Point out which list Joy should scroll. He slows down before lifting his finger so you can follow the rows, even when the list sits inside another one.
- Joy can add text at the end of a field or remove an exact ending without rewriting the rest. He can also double-tap, hold and drag, adjust a slider, turn a wheel one step, or wait up to five seconds for something to appear or disappear.
- Joy checks his answer against a separate reading of the screen. He can tell when Android left controls out of a long list and notice a brief message after a press.
- If Tailscale failed to start, Veloride tries again when you return to the app. It no longer opens an old sign-in page after a failed attempt.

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
