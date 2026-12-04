import { useEffect, useRef, type ComponentRef } from 'react';
import { Keyboard, ScrollView, TextInput, type ScrollViewProps } from 'react-native';

/** Scroll only the focused input into view once the native keyboard has settled. */
export function KeyboardAwareScrollView(props: ScrollViewProps) {
  const scroll = useRef<ComponentRef<typeof ScrollView>>(null);
  const hasFocus = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const revealFocusedInput = () => {
    if (timer.current) clearTimeout(timer.current);
    timer.current = setTimeout(() => {
      const input = TextInput.State.currentlyFocusedInput();
      if (hasFocus.current && input) scroll.current?.scrollResponderScrollNativeHandleToKeyboard(input, 24, true);
    }, 100);
  };
  useEffect(() => {
    const subscription = Keyboard.addListener('keyboardDidShow', revealFocusedInput);
    return () => { subscription.remove(); if (timer.current) clearTimeout(timer.current); };
  }, []);
  return <ScrollView {...props} ref={scroll} automaticallyAdjustKeyboardInsets onFocus={(event) => {
    hasFocus.current = true;
    props.onFocus?.(event);
    revealFocusedInput();
  }} onBlur={(event) => {
    hasFocus.current = false;
    props.onBlur?.(event);
  }} />;
}
