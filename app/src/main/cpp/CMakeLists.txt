cmake_minimum_required(VERSION 3.22)
project(minivoice CXX)

add_library(minivoice SHARED minivoice.cpp)
target_include_directories(minivoice PRIVATE
  third_party/signalsmith-stretch/include
  third_party/signalsmith-linear/include)
target_compile_features(minivoice PRIVATE cxx_std_17)
target_compile_options(minivoice PRIVATE -O3 -Wno-deprecated-declarations)
