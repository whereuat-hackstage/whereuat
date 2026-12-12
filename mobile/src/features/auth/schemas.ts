import { z } from 'zod';

/**
 * Client-side validation, mirroring the backend rules (design §11.1) so users get
 * instant feedback. The backend still validates everything; these are a convenience.
 */
const username = z
  .string()
  .trim()
  .regex(/^[A-Za-z0-9_.]{3,20}$/, '3-20 characters: letters, digits, "_" or "."');

const email = z.string().trim().toLowerCase().pipe(z.email('Enter a valid email address'));

const password = z.string().min(10, 'At least 10 characters').max(128, 'At most 128 characters');

const code = z.string().regex(/^\d{6}$/, 'Enter the 6-digit code');

export const signUpSchema = z
  .object({
    username,
    email,
    password,
    confirmPassword: z.string(),
  })
  .refine((values) => values.password === values.confirmPassword, {
    message: 'Passwords do not match',
    path: ['confirmPassword'],
  });

export const signInSchema = z.object({
  identifier: z.string().trim().min(1, 'Enter your username or email'),
  password: z.string().min(1, 'Enter your password'),
});

export const verifyEmailSchema = z.object({ code });

export const forgotPasswordSchema = z.object({ email });

export const resetPasswordSchema = z
  .object({
    code,
    newPassword: password,
    confirmPassword: z.string(),
  })
  .refine((values) => values.newPassword === values.confirmPassword, {
    message: 'Passwords do not match',
    path: ['confirmPassword'],
  });

export type SignUpValues = z.infer<typeof signUpSchema>;
export type SignInValues = z.infer<typeof signInSchema>;
export type VerifyEmailValues = z.infer<typeof verifyEmailSchema>;
export type ForgotPasswordValues = z.infer<typeof forgotPasswordSchema>;
export type ResetPasswordValues = z.infer<typeof resetPasswordSchema>;
