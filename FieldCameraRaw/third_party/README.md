# Native dependencies

- LibRaw 0.22.3 provides DNG unpacking and Bayer development. This project uses the CDDL 1.0 distribution option. The original source archive is included and the build compiles it into a separate shared library. Copyright and license text ship in the APK. [Upstream release](https://github.com/LibRaw/LibRaw/releases/tag/0.22.3)
- libjpeg-turbo 3.1.3 provides row-wise JPEG encoding. The source archive and applicable license material ship with the project and APK. [Upstream release](https://github.com/libjpeg-turbo/libjpeg-turbo/releases/tag/3.1.3)

CMake verifies both pinned archive hashes before building. No native dependency is fetched at build time.
