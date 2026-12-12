import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { router } from 'expo-router';
import { Controller, useForm } from 'react-hook-form';

import { authApi } from '@/api/auth';
import { Button } from '@/components/ui/button';
import { Message } from '@/components/ui/message';
import { Screen } from '@/components/ui/screen';
import { TextField } from '@/components/ui/text-field';
import { errorMessage } from '@/features/auth/error-messages';
import { type ForgotPasswordValues, forgotPasswordSchema } from '@/features/auth/schemas';

export default function ForgotPasswordScreen() {
  const { control, handleSubmit, formState } = useForm<ForgotPasswordValues>({
    resolver: zodResolver(forgotPasswordSchema),
    defaultValues: { email: '' },
  });

  const forgot = useMutation({
    mutationFn: ({ email }: ForgotPasswordValues) => authApi.forgotPassword(email),
    // The backend answers the same for unknown emails, so we always move on.
    onSuccess: (_data, { email }) =>
      router.push({ pathname: '/reset-password', params: { email } }),
  });

  const onSubmit = () => void handleSubmit((values) => forgot.mutate(values))();

  return (
    <Screen title="Reset password" subtitle="We'll email you a code to set a new password.">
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
            returnKeyType="send"
            onSubmitEditing={onSubmit}
            error={formState.errors.email?.message}
          />
        )}
      />
      <Message text={forgot.error ? errorMessage(forgot.error) : null} />
      <Button title="Send code" onPress={onSubmit} loading={forgot.isPending} />
      <Button title="Back to log in" variant="link" onPress={() => router.back()} />
    </Screen>
  );
}
