import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { router, useLocalSearchParams } from 'expo-router';
import { Controller, useForm } from 'react-hook-form';

import { authApi } from '@/api/auth';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { errorMessage } from '@/features/auth/error-messages';
import { type ResetPasswordValues, resetPasswordSchema } from '@/features/auth/schemas';

export default function ResetPasswordScreen() {
  const { email = '' } = useLocalSearchParams<{ email: string }>();

  const { control, handleSubmit, formState } = useForm<ResetPasswordValues>({
    resolver: zodResolver(resetPasswordSchema),
    defaultValues: { code: '', newPassword: '', confirmPassword: '' },
  });

  const resetPassword = useMutation({
    mutationFn: ({ code, newPassword }: ResetPasswordValues) =>
      authApi.resetPassword({ email, code, newPassword }),
    onSuccess: () =>
      router.dismissTo({
        pathname: '/sign-in',
        params: { notice: 'Password changed. Log in with your new password.' },
      }),
  });

  const onSubmit = () => void handleSubmit((values) => resetPassword.mutate(values))();

  return (
    <Screen
      title="New password"
      subtitle={`If ${email} has an account, we sent it a 6-digit code.`}
    >
      <Controller
        control={control}
        name="code"
        render={({ field }) => (
          <TextField
            label="Code"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            keyboardType="number-pad"
            textContentType="oneTimeCode"
            autoComplete="one-time-code"
            maxLength={6}
            error={formState.errors.code?.message}
          />
        )}
      />
      <Controller
        control={control}
        name="newPassword"
        render={({ field }) => (
          <TextField
            label="New password"
            value={field.value}
            onChangeText={field.onChange}
            onBlur={field.onBlur}
            secureTextEntry
            autoComplete="new-password"
            textContentType="newPassword"
            error={formState.errors.newPassword?.message}
          />
        )}
      />
      <Controller
        control={control}
        name="confirmPassword"
        render={({ field }) => (
          <TextField
            label="Confirm new password"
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
      <Message text={resetPassword.error ? errorMessage(resetPassword.error) : null} />
      <Button title="Change password" onPress={onSubmit} loading={resetPassword.isPending} />
    </Screen>
  );
}
