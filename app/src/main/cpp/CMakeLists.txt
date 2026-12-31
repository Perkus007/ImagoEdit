cmake_minimum_required(VERSION 3.22.1)
project(imagoedit C)

set(CMAKE_BUILD_TYPE Release)
add_library(imagoedit SHARED kernels.c blur.c lanczos.c deformation.c heal.c)
target_link_libraries(imagoedit PRIVATE jnigraphics m)
