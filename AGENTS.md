# AGENTS.md

## Language
- Write scripts and code in English: code, comments, menu texts, status and error messages. This applies to `provision/` and `led-app/`.

## Tests on the tablet
- Some tests need someone watching the tablet (display off/on, lighting, LED, potentiometer, sound, beacon). Never start them after a fixed delay.
- First describe what will happen, how long it takes and what to watch for. Then wait until the person says they are ready, and only then run the test.

## Proposals
- Mark every proposal that has not been tried as untested. Verify claims about device behaviour (full screen, compatibility, permissions) or state them as assumptions.
- When something is reported as working, say which parts of earlier proposals are still not implemented.
- A test over one path (for example `adb forward` instead of the shell context) does not prove the target path. Check the difference first.
