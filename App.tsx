import React, { useCallback } from 'react';
import { View, Text, Button, StyleSheet } from 'react-native';
import ANRTrigger from './ANRTrigger';

async function triggerNativeMethod(method: () => Promise<string>, description: string) {
  console.log(`[ANR Test] NATIVE: Triggering ${description}`);

  try {
    const result = await method();

    console.log('[ANR Test] NATIVE Result:', result);
  } catch (e) {
    console.error('[ANR Test] NATIVE Error:', e);
  }
}


const HomeScreen = () => {
  const nativeTrigger = useCallback(async () => {
    await triggerNativeMethod(
      () => ANRTrigger.triggerSimultaneousMountUnmount(20),
      'simultaneous mount/unmount from native side'
    );
  }, []);

  const nativeReanimatedRace = useCallback(async () => {
    await triggerNativeMethod(
      () => ANRTrigger.forceReanimatedCommitDuringMount(),
      'forcing Reanimated commit during mount'
    );
  }, []);

  return (
    <View style={styles.container}>
      <Text style={styles.title}>ANR Reproduction (Native Triggers)</Text>
      <Text style={styles.description}>
        Direct native calls to FabricUIManager to force:{'\n'}
        • Main thread: reportMount() → lock_shared(){'\n'}
        • Background thread: stopSurface() → exclusive lock{'\n'}
        • JS thread: Reanimated commit → lock_shared(){'\n'}
      </Text>

      <View style={styles.buttonContainer}>
        <Button
          title="NATIVE: Direct Mount/Unmount (20x)"
          onPress={nativeTrigger}
          color="darkgreen"
        />
        <View style={styles.spacer} />
        <Button
          title="NATIVE: Reanimated Race Condition"
          onPress={nativeReanimatedRace}
          color="teal"
        />
      </View>

      <View style={styles.infoBox}>
        <Text style={styles.infoTitle}>How to Detect ANR:</Text>
        <Text style={styles.infoText}>
          1. Watch Metro logs for native module output{'\n'}
          2. Android shows "App isn't responding" after 5s{'\n'}
          3. Check: adb logcat | grep -E "ANRTrigger|ANR in"{'\n'}
          4. Look for: "Some operations timed out"{'\n'}
        </Text>
      </View>

      <View style={styles.warningBox}>
        <Text style={styles.warningText}>
          {'[WARNING]'} Native triggers use multi-threading to create{'\n'}
          true simultaneous Fabric API calls
        </Text>
      </View>
    </View>
  );
};

const App = () => <HomeScreen />;

const styles = StyleSheet.create({
  container: {
    flex: 1,
    justifyContent: 'center',
    alignItems: 'center',
    padding: 20,
  },
  title: {
    fontSize: 24,
    fontWeight: 'bold',
    marginBottom: 10,
  },
  description: {
    fontSize: 14,
    color: '#666',
    textAlign: 'center',
    marginBottom: 20,
    lineHeight: 20,
  },
  buttonContainer: {
    width: '100%',
    marginVertical: 20,
  },
  spacer: {
    height: 10,
  },
  infoBox: {
    marginTop: 20,
    padding: 15,
    backgroundColor: '#e3f2fd',
    borderRadius: 8,
    borderWidth: 1,
    borderColor: '#2196f3',
  },
  infoTitle: {
    fontSize: 13,
    fontWeight: 'bold',
    color: '#1565c0',
    marginBottom: 8,
    textAlign: 'center',
  },
  infoText: {
    fontSize: 12,
    color: '#1565c0',
    textAlign: 'center',
    lineHeight: 18,
  },
  warningBox: {
    marginTop: 10,
    padding: 15,
    backgroundColor: '#fff3cd',
    borderRadius: 8,
    borderWidth: 1,
    borderColor: '#ffc107',
  },
  warningText: {
    fontSize: 12,
    color: '#856404',
    textAlign: 'center',
  },
});

export default App;