# ANR Reproduction - React Native Fabric Lock Contention

This project reproduces a production ANR (Application Not Responding) issue caused by lock contention in React Native's Fabric architecture.

## 🔴 Issue Description

**Root Cause:** Deadlock in `ShadowTreeRegistry` when multiple threads compete for locks:

1. **Main Thread** calls `reportMount()` → waits for `lock_shared()`
2. **Background Thread** holds exclusive lock during `stopSurface()`
3. **JS Thread** (Reanimated) tries to commit layout changes → waits for `lock_shared()`

**Result:** Main thread blocked for 5+ seconds → Android ANR dialog

### Stack Trace (Production)

**Main Thread (Blocked):**
```cpp
#04 pc 0xe0c48 std::__ndk1::__shared_mutex_base::lock_shared + 64
#05 pc 0x405ab8 facebook::react::ShadowTreeRegistry::visit const + 56
#06 pc 0x436c8c facebook::react::UIManager::reportMount const + 92
#07 pc 0x2a5564 facebook::react::FabricUIManagerBinding::reportMount + 488
```

**Background Thread (Holding Exclusive Lock):**
```cpp
#04 pc 0xe0b50 std::__ndk1::__shared_mutex_base::lock + 88
#05 pc 0x405940 facebook::react::ShadowTreeRegistry::remove const + 44
#06 pc 0x435740 facebook::react::UIManager::stopSurface const + 84
#07 pc 0x42028c facebook::react::SurfaceHandler::stop const + 68
#08 pc 0x2a8234 facebook::react::FabricUIManagerBinding::stopSurfaceWithSurfaceHandler + 612
```

**JS Thread (Waiting):**
```cpp
#04 pc 0xe0c48 std::__ndk1::__shared_mutex_base::lock_shared + 64
#05 pc 0x405c2c facebook::react::ShadowTreeRegistry::enumerate const + 52
#06 pc 0x67910 reanimated::ReanimatedCommitHook::maybeInitializeLayoutAnimations + 132
#07 pc 0x67ac8 reanimated::ReanimatedCommitHook::shadowTreeWillCommit + 72
```

## 🔧 Reproduction Approach

### Native Module Implementation

This project uses a **native Kotlin module** (`ANRTriggerModule`) that directly calls FabricUIManager methods via Java reflection to create the exact lock contention scenario:

**Strategy:**
1. Launch 20 background threads that simultaneously hammer FabricUIManager methods
2. Use `CyclicBarrier` to ensure all threads start at exactly the same moment
3. Each background thread calls methods in tight loops (10,000 iterations) to hold locks
4. After 100ms, post a task to the **main thread** to call the same FabricUIManager method
5. Main thread blocks waiting for locks held by background threads
6. Android detects frozen UI thread after 5 seconds → ANR dialog appears

**Key Code (`ANRTriggerModule.kt`):**
```kotlin
// Background threads hold locks
for (i in 1..count) {
    executor.submit {
        barrier.await()
        for (iteration in 1..10000) {
            foundMethod.invoke(fabricUIManager, ...) // Holds lock
        }
    }
}

// Main thread blocks on same lock
Handler(Looper.getMainLooper()).post {
    foundMethod.invoke(fabricUIManager, ...) // BLOCKS HERE
}
```

**Methods Used:**
- `receiveEvent()`
- `updateRootLayoutSpecs()`
- `onHostResume()` / `onHostPause()`
- `synchronouslyUpdateViewOnUIThread()`

The module scans available FabricUIManager methods via reflection and selects one that exists in the current RN version.

## 🚀 How to Reproduce

### Prerequisites
```bash
yarn install
```

### Run the App
```bash
# Android
yarn android
```

### Trigger the ANR

The app provides two native trigger buttons:

**Button 1: "NATIVE: Direct Mount/Unmount (20x)"** Recommended
- Launches 20 background threads that hammer FabricUIManager methods
- Main thread joins the contention and blocks
- Should trigger ANR within 5-10 seconds
- Most reliable reproduction method

**Button 2: "NATIVE: Reanimated Race Condition"**
- Creates 3-way race condition between threads
- Attempts to replicate exact production scenario
- Less reliable but more accurate to production stack trace

### What Happens

When you tap the button:

1. **Console logs show:**
   ```
   [ANR Test] NATIVE: Triggering simultaneous mount/unmount from native side
   ANRTrigger: Starting simultaneous operations with count=20
   ANRTrigger: Scanning FabricUIManager methods...
   ANRTrigger: Found method: receiveEvent
   ANRTrigger: Using method: receiveEvent to create deadlock
   ANRTrigger: Background Thread-XXX acquiring locks
   ANRTrigger: MAIN THREAD: Attempting to acquire lock (this will block!)
   ```

2. **App freezes:**
   - UI becomes completely unresponsive
   - Touch events are tracked but not processed
   - No animations or updates

3. **After ~5 seconds:**
   - Android system detects ANR
   - "App Not Responding" dialog appears
   - Options: "Wait" or "Close app"

## ✅ How to Verify It's a Real ANR

### Method 1: Android System Dialog (Most Obvious)

After the app freezes for ~5 seconds, Android shows:
```
┌─────────────────────────────────┐
│  ANRRepro isn't responding      │
│                                 │
│  Do you want to close it?       │
│                                 │
│  [Wait]  [Close app]            │
└─────────────────────────────────┘
```

### Method 2: ADB Logcat (Most Reliable)

Run in a separate terminal before testing:
```bash
adb logcat | grep "ANR"
```

When ANR occurs, you'll see:
```
ActivityManager: ANR in com.anrrepro (ANRRepro)
ActivityManager: Reason: Input dispatching timed out (waiting to send key event)
```

### Method 3: Get Full Stack Trace

**Pull ANR traces:**
```bash
adb pull /data/anr/traces.txt ./anr_trace.txt
```

**Or use dumpsys:**
```bash
adb shell dumpsys dropbox --print | grep -A 50 "anr"
```

Look for stack traces matching the production crash:
```
main (native):
#04 pc 0xe0c48 std::__ndk1::__shared_mutex_base::lock_shared + 64
#05 pc 0x405ab8 facebook::react::ShadowTreeRegistry::visit const + 56
```

### Method 4: Visual Signs

**During ANR:**
- App completely frozen (no touch response)
- Screen stuck mid-frame
- No animations
- Can't press back button or navigate

**After ANR:**
- App force closes
- OR returns to home screen
- OR shows crash dialog

### Method 5: Check Process State

```bash
adb shell dumpsys activity processes | grep -A 20 ANRRepro
```

Look for process state showing "not responding" or stopped threads.

## 🛠️ Technical Details

### Implementation Architecture

**Files:**
- `ANRTriggerModule.kt` - Native Kotlin module using reflection to call FabricUIManager
- `ANRTriggerPackage.kt` - Registers native module
- `ANRTrigger.ts` - TypeScript bridge to native methods
- `App.tsx` - UI with trigger buttons
- `MainApplication.kt` - Registers ANRTriggerPackage

### Lock Contention Mechanism

**The Problem:**
React Native Fabric's `ShadowTreeRegistry` uses a shared mutex:
- **Shared lock (`lock_shared`)**: Multiple readers can hold simultaneously
- **Exclusive lock (`lock`)**: Only one writer, blocks all readers

**The Deadlock:**
```
Time 0: Background threads acquire locks (via FabricUIManager methods)
Time 100ms: Main thread tries to acquire lock → BLOCKS
Time 5s: Android detects main thread frozen → ANR
```

### Thread Competition Pattern:

1. **Background Threads (20x)**:
   - Call `FabricUIManager.receiveEvent()` (or similar) 10,000 times each
   - Hold locks during invocation
   - Create maximum contention

2. **Main Thread (UI)**:
   - Attempts to call same method via `Handler(Looper.getMainLooper()).post()`
   - Waits indefinitely for background threads to release locks
   - Android monitors main thread → triggers ANR after 5 seconds

### Why Reflection?

The exact methods from the production stack trace (`reportMount`, `stopSurface`) are:
- Private/internal APIs
- May not exist in all RN versions
- Require valid surface IDs to invoke

Instead, we use reflection to:
- Scan all available `FabricUIManager` methods
- Find public/accessible methods that still touch `ShadowTreeRegistry`
- Use methods like `receiveEvent`, `updateRootLayoutSpecs` that are more stable

## 🌍 Environment

- **React Native**: 0.81.1 (New Architecture/Fabric enabled)
- **Reanimated**: 3.19.3
- **Platform**: Android (arm64-v8a)
- **Build Type**: Debug and Release both affected

## ⚠️ Notes & Warnings

### Important Considerations:

- **Timing-dependent**: May not reproduce on every attempt
- **Device-specific**: Physical devices reproduce more reliably than emulators
- **Thread scheduling**: Depends on CPU load and Android scheduler
- **RN version**: Issue exists in production on RN 0.81.1 with Fabric enabled

### Tips for Successful Reproduction:

✅ Use a physical Android device if possible
✅ Close other apps to reduce CPU load
✅ Try multiple times if first attempt doesn't trigger ANR
✅ Monitor `adb logcat` to see thread activity
✅ Use debug build for more verbose logging

### If ANR Doesn't Occur:

1. **Check Fabric is enabled**:
   ```bash
   adb logcat | grep "Fabric"
   ```
   Should see "FabricUIManager" initialization logs

2. **Verify native module loaded**:
   ```bash
   adb logcat | grep "ANRTrigger"
   ```
   Should see method scanning logs

3. **Try increasing thread count**: Edit `App.tsx`:
   ```typescript
   await ANRTrigger.triggerSimultaneousMountUnmount(50); // Increase from 20
   ```

4. **Check device performance**: Slower devices may reproduce more easily

## 🔍 Debugging & Analysis

### Capture ANR Trace

**Method 1: Automatic trace**
```bash
adb pull /data/anr/traces.txt
```

**Method 2: Manual debuggerd**
```bash
# Get PID
adb shell ps | grep anrrepro

# Generate trace
adb shell debuggerd -b [PID] > anr_backtrace.txt
```

### Analyze Threads

When ANR occurs, look for:
- Main thread: `BLOCKED` state in `lock_shared`
- Background threads: `RUNNABLE` holding locks
- JS thread: May also be `BLOCKED` if Reanimated involved

### Compare to Production

Production stack trace shows:
- Main: `ShadowTreeRegistry::visit` (from `reportMount`)
- Background: `ShadowTreeRegistry::remove` (from `stopSurface`)
- JS: `ReanimatedCommitHook` (from layout animations)

Local reproduction may show:
- Main: Blocked in any FabricUIManager method
- Background: Multiple threads in same method
- Key: Main thread must be blocked, that's what triggers ANR

## 🔗 Related Information

**Crashlytics Issue ID**: `f4891dc99f35cb83c177f088c540e12f`

**Observed in Production**:
- React Native 0.81.1
- Reanimated 3.19.3 with layout animations
- Release builds

**Potential Root Causes**:
- Fabric's `ShadowTreeRegistry` lock design
- Reanimated's commit hooks competing with mount/unmount
- Rapid surface lifecycle changes (mount/unmount)
- Background thread pool contention
