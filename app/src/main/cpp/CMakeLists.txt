cmake_minimum_required(VERSION 3.22.1)
project(tiedun_engine C)

add_library(tiedun_engine SHARED shell_engine.c)

# 仅使用 libc/POSIX，不依赖任何第三方库
target_compile_options(tiedun_engine PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
