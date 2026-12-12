# WhereUAt mobile

## Groups and offline invitations

Start the [backend](../backend/README.md) and [QR Function](../functions/qr/README.md).
Copy `.env.example` to `.env.local` and set `EXPO_PUBLIC_API_URL` and
`EXPO_PUBLIC_QR_URL` to addresses reachable from your device. The QR URL
includes `/api/qr`. Set `EXPO_PUBLIC_USE_MOCKS=false` for local integration.
Rebuild the development client after installing native dependencies.

Run `npm run test:groups` with Node 22.15+ for cache tests. On a device:

1. Sign in, create a group, and wait for the QR to appear.
2. Enable airplane mode, go back to the list and reopen the group. The QR
   should still appear. Repeat after a cold start with a bundled build.
3. Go online and stop the QR Function. Replace the code. Check that the old
   QR disappears and the share action offers the new link. Restart the
   Function and retry.
4. With a second member, test removal and leaving. Refresh the list on the
   second device and confirm the group disappears. Sign out and check that
   another account cannot see the previous account's invitations.

The map subscription can forward membership and rotation events to
`groupEvent`. The app also refreshes on foreground entry.

## Joining a group

Run `npm run test:invite` for invitation parsing and concurrent join tests.
Rebuild the development client with `expo-camera` before testing on phones.

1. On phone A, open a group. On phone B, choose **Scan group QR** and allow
   camera access. Scanning A's QR should open the group immediately.
2. Scan again and check that the member appears only once.
3. Sign out on B and open A's shared `whereuat://join/{joinCode}` link.
   Sign in to resume the invitation or dismiss it on the login screen.
   Pending invitations stay in memory only until the app process exits.
4. Rotate the invitation on A and check that B rejects the old link.
   Deny camera access and verify that the new shared link still works.

This is an [Expo](https://expo.dev) project created with [`create-expo-app`](https://www.npmjs.com/package/create-expo-app).

## Finding friends without internet

Every signed-in phone advertises a Bluetooth beacon id and listens for other WhereUAt phones.
Phones that are online pass the ids they hear, with their own position, to the server, which
uses that position for friends whose phones are offline (design §8.8). The radio is a local
Expo module in [`modules/whereuat-beacon`](modules/whereuat-beacon) (Swift and Kotlin), so it
needs a development build (`npx expo run:ios` / `run:android`) and a real phone: it does
nothing in Expo Go, on the web or in the simulator, which has no Bluetooth.

## Get started

1. Install dependencies

   ```bash
   npm install
   ```

2. Start the app

   ```bash
   npx expo start
   ```

In the output, you'll find options to open the app in a

- [development build](https://docs.expo.dev/develop/development-builds/introduction/)
- [Android emulator](https://docs.expo.dev/workflow/android-studio-emulator/)
- [iOS simulator](https://docs.expo.dev/workflow/ios-simulator/)
- [Expo Go](https://expo.dev/go), a limited sandbox for trying out app development with Expo

You can start developing by editing the files inside the **src/app** directory. This project uses [file-based routing](https://docs.expo.dev/router/introduction).

## Get a fresh project

When you're ready, run:

```bash
npm run reset-project
```

This command will move the starter code to the **example** directory and create a blank **src/app** directory where you can start developing.

### Other setup steps

- To set up ESLint for linting, run `npx expo lint`, or follow our guide on ["Using ESLint and Prettier"](https://docs.expo.dev/guides/using-eslint/)
- If you'd like to set up unit testing, follow our guide on ["Unit Testing with Jest"](https://docs.expo.dev/develop/unit-testing/)
- Learn more about the TypeScript setup in this template in our guide on ["Using TypeScript"](https://docs.expo.dev/guides/typescript/)

## Learn more

To learn more about developing your project with Expo, look at the following resources:

- [Expo documentation](https://docs.expo.dev/): Learn fundamentals, or go into advanced topics with our [guides](https://docs.expo.dev/guides).
- [Learn Expo tutorial](https://docs.expo.dev/tutorial/introduction/): Follow a step-by-step tutorial where you'll create a project that runs on Android, iOS, and the web.

## Join the community

Join our community of developers creating universal apps.

- [Expo on GitHub](https://github.com/expo/expo): View our open source platform and contribute.
- [Discord community](https://chat.expo.dev): Chat with Expo users and ask questions.
