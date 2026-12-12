import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { router, useLocalSearchParams } from 'expo-router';
import { Controller, useForm } from 'react-hook-form';

import { authApi } from '@/api/auth';
import { isApiError } from '@/api/errors';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { errorMessage } from '@/features/auth/error-messages';
import { type SignInValues, signInSchema } from '@/features/auth/schemas';
import { useAuthStore } from '@/features/auth/store';
import { useInvite } from '@/features/invite/store';

export default function SignInScreen() {
  const { notice } = useLocalSearchParams<{ notice?: string }>();
  const signedIn = useAuthStore((state) => state.signedIn);
  const { pending, clear } = useInvite();

  const { control, handleSubmit, formState } = useForm<SignInValues>({
    resolver: zodResolver(signInSchema),
    defaultValues: { identifier: '', password: '' },
  });

  const login = useMutation({
    mutationFn: authApi.login,
    onSuccess: () => signedIn(),
    onError: async (error, values) => {
      // Pending account: send a fresh code and continue with verification.
      if (isApiError(error, 'EMAIL_NOT_VERIFIED') && values.identifier.includes('@')) {
        await authApi.resendVerification(values.identifier).catch(() => undefined);
        router.push({ pathname: '/verify-email', params: { email: values.identifier } });
      }
    },
  });

  const onSubmit = () => void handleSubmit((values) => login.mutate(values))();

  const loginError =
    isApiError(login.error, 'EMAIL_NOT_VERIFIED') && !login.variables?.identifier.includes('@')
      ? 'Confirm your email first: log in with your email address to get a new code.'
      : login.error && !isApiError(login.error, 'EMAIL_NOT_VERIFIED')
        ? errorMessage(login.error)
        : null;

  return (
    <Screen title="WhereUAt" subtitle="See where your friends are, live.">
      <Message text={notice} tone="success" />
      {pending && (
        <>
          <Message text="Sign in to join the group from your invitation." tone="success" />
          <Button title="Dismiss invitation" variant="link" onPress={clear} />
        </>
      )}
      <Controller
        control={control}
        name="identifier"
        render={({ field }) => (
          <TextField
            label="Username or email"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            autoComplete="username"
            textContentType="username"
            error={formState.errors.identifier?.message}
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
            autoComplete="current-password"
            textContentType="password"
            returnKeyType="go"
            onSubmitEditing={onSubmit}
            error={formState.errors.password?.message}
          />
        )}
      />
      <Message text={loginError} />
      <Button title="Log in" onPress={onSubmit} loading={login.isPending} />
      <Button
        title="Forgot password?"
        variant="link"
        onPress={() => router.push('/forgot-password')}
      />
      <Button title="No account? Sign up" variant="link" onPress={() => router.push('/sign-up')} />
    </Screen>
  );
}
