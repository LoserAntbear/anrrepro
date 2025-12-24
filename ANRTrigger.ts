import { NativeModules } from 'react-native';

interface ANRTriggerModuleInterface {
  triggerSimultaneousMountUnmount(count: number): Promise<string>;
  forceReanimatedCommitDuringMount(): Promise<string>;
}

const { ANRTrigger } = NativeModules;

export default ANRTrigger as ANRTriggerModuleInterface;
