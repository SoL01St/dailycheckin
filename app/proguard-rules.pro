# App components referenced by the manifest, WorkManager or the app itself.
-keep class io.github.sol01st.dailycheckin.MainActivity { *; }
-keep class io.github.sol01st.dailycheckin.WebActivity { *; }
-keep class io.github.sol01st.dailycheckin.SigninService { *; }
-keep class io.github.sol01st.dailycheckin.BootReceiver { *; }
-dontwarn org.json.**
-keep class io.github.sol01st.dailycheckin.SigninWorker { *; }
-keep class io.github.sol01st.dailycheckin.SigninEngine { *; }
