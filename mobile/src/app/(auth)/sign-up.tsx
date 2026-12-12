import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { router } from 'expo-router';
import { Controller, useForm } from 'react-hook-form';

import { authApi } from '@/api/auth';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { errorMessage } from '@/features/auth/error-messages';
import { type SignUpValues, signUpSchema } from '@/features/auth/schemas';

export default function SignUpScreen() {
  const { control, handleSubmit, formState, getValues } = useForm<SignUpValues>({
    resolver: zodResolver(signUpSchema),
    defaultValues: { username: '', email: '', password: '', confirmPassword: '' },
  });

  const goToVerify = (email: string) =>
    router.push({ pathname: '/verify-email', params: { email } });

  const register = useMutation({
    mutationFn: ({ username, email, password }: SignUpValues) =>
      authApi.register({ username, email, password }),
    onSuccess: (_data, values) => goToVerify(values.email),
  });

  // EMAIL_TAKEN may be the user's own unverified account: let them ask for a new code.
  const resend = useMutation({
    mutationFn: () => authApi.resendVerification(getValues('email')),
    onSuccess: () => goToVerify(getValues('email')),
  });

  const onSubmit = () => void handleSubmit((values) => register.mutate(values))();
  const emailTaken = isApiError(register.error, 'EMAIL_TAKEN');

  return (
    <Screen title="Create account" subtitle="We'll email you a 6-digit code to confirm it.">
      <Controller
        control={control}
        name="username"
        render={({ field }) => (
          <TextField
            label="Username"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            autoComplete="username-new"
            textContentType="username"
            error={formState.errors.username?.message}
          />
        )}
      />
      <Controller
        control={control}
        name="email"
        render={({ field }) => (
          <TextField
            label="Email"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            keyboardType="email-address"
            autoComplete="email"
            textContentType="emailAddress"
            error={formState.errors.email?.message}
          />
        )}
      />
      <Controller
        control={control}
        name="password"
        render={({ field }) => (
          <TextField
            label="Password"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            secureTextEntry
            autoComplete="new-password"
            textContentType="newPassword"
            error={formState.errors.password?.message}
          />
        )}
      />
      <Controller
        control={control}
        name="confirmPassword"
        render={({ field }) => (
          <TextField
            label="Confirm password"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            secureTextEntry
            autoComplete="new-password"
            textContentType="newPassword"
            returnKeyType="go"
            onSubmitEditing={onSubmit}
            error={formState.errors.confirmPassword?.message}
          />
        )}
      />
      <Message
        text={
          emailTaken
            ? 'This email is already registered. If you never confirmed it, we can send a new code.'
            : register.error
              ? errorMessage(register.error)
              : null
        }
      />
      {emailTaken ? (
        <Button title="Resend code" onPress={() => resend.mutate()} loading={resend.isPending} />
      ) : (
        <Button title="Sign up" onPress={onSubmit} loading={register.isPending} />
      )}
      <Button
        title="Already have an account? Log in"
        variant="link"
        onPress={() => router.back()}
      />
    </Screen>
  );
}
