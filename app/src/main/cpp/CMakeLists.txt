cmake_minimum_required(VERSION 3.18)
project(aipdf C)
# PDFium is downloaded by the build (see .github/workflows/build.yml) into app/pdfium.
# Without it the app still works: it falls back to Android's own PDF engine and PDFBox.
set(PDFIUM_DIR ${CMAKE_SOURCE_DIR}/../../../pdfium)
if(EXISTS ${PDFIUM_DIR}/lib/libpdfium.so)
    add_library(pdfium SHARED IMPORTED)
    set_target_properties(pdfium PROPERTIES IMPORTED_LOCATION ${PDFIUM_DIR}/lib/libpdfium.so)
    add_library(aipdf SHARED aipdf.c)
    target_include_directories(aipdf PRIVATE ${PDFIUM_DIR}/include)
    target_link_libraries(aipdf pdfium m)
endif()
