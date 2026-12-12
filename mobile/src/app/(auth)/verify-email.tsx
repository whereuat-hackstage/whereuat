import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { router, useLocalSearchParams } from 'expo-router';
import { useEffect, useState } from 'react';
import { Controller, useForm } from 'react-hook-form';

import { authApi } from '@/api/auth';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { errorMessage } from '@/features/auth/error-messages';
import { type VerifyEmailValues, verifyEmailSchema } from '@/features/auth/schemas';
import { useAuthStore } from '@/features/auth/store';

/** The backend allows one resend per 60 s (design §11.1). */
const RESEND_COOLDOWN_S = 60;

export default function VerifyEmailScreen() {
  const { email = '' } = useLocalSearchParams<{ email: string }>();
  const signedIn = useAuthStore((state) => state.signedIn);
  const [cooldown, setCooldown] = useState(RESEND_COOLDOWN_S);

  useEffect(() => {
    if (cooldown <= 0) {
      return;
    }
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  const { control, handleSubmit, formState, reset } = useForm<VerifyEmailValues>({
    resolver: zodResolver(verifyEmailSchema),
    defaultValues: { code: '' },
  });

  const verify = useMutation({
    mutationFn: ({ code }: VerifyEmailValues) => authApi.verifyEmail({ email, code }),
    // Tokens are stored; flipping the auth state makes the router show the app.
    onSuccess: () => signedIn(),
    onError: (error) => {
      if (isApiError(error, 'EMAIL_ALREADY_VERIFIED')) {
        router.replace({
          pathname: '/sign-in',
          params: { notice: 'Your email is already confirmed. Log in.' },
        });
      }
    },
  });

  const resend = useMutation({
    mutationFn: () => authApi.resendVerification(email),
    onSuccess: () => {
      reset();
      verify.reset();
      setCooldown(RESEND_COOLDOWN_S);
    },
  });

  const onSubmit = () => void handleSubmit((values) => verify.mutate(values))();

  return (
    <Screen title="Check your email" subtitle={`Enter the 6-digit code we sent to ${email}.`}>
      <Controller
        control={control}
        name="code"
        render={({ field }) => (
          <TextField
            label="Code"
            value={field.value}
            onChangeText={(text) => {
              field.onChange(text);
              // Submit as soon as the 6th digit is in (also when autofilled from SMS/email).
              if (/^\d{6}$/.test(text)) {
                onSubmit();
              }
            }}
            onBlur={field.onBlur}
            keyboardType="number-pad"
            textContentType="oneTimeCode"
            autoComplete="one-time-code"
            maxLength={6}
            error={formState.errors.code?.message}
          />
        )}
      />
      <Message text={verify.error ? errorMessage(verify.error) : null} />
      <Message text={resend.isSuccess ? 'New code sent.' : null} tone="success" />
      <Button title="Confirm" onPress={onSubmit} loading={verify.isPending} />
      <Button
        title={cooldown > 0 ? `Resend code in ${cooldown}s` : 'Resend code'}
        variant="link"
        disabled={cooldown > 0}
        loading={resend.isPending}
        onPress={() => resend.mutate()}
      />
    </Screen>
  );
}
