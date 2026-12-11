cmake_minimum_required(VERSION 3.16)
project(geometry LANGUAGES C CXX)

add_library(geometry STATIC rectangle.c square.cpp overloads.cpp virtual.cpp)
add_library(broken OBJECT EXCLUDE_FROM_ALL broken.c)
