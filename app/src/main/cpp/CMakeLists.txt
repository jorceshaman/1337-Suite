cmake_minimum_required(VERSION 3.22.1)
project(suite1337_native LANGUAGES C CXX)

if(POLICY CMP0169)
    cmake_policy(SET CMP0169 OLD)
endif()

include(FetchContent)
find_package(ZLIB REQUIRED)
find_library(LOG_LIB log)

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_C_STANDARD 17)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Keep downloaded source archives inside CMake build tree (.cxx is gitignored)
set(FETCHCONTENT_QUIET OFF)

FetchContent_Declare(
    libraw
    URL https://github.com/LibRaw/LibRaw/archive/refs/tags/0.21.4.tar.gz
    URL_HASH SHA256=8baeb5253c746441fadad62e9c5c43ff4e414e41b0c45d6dcabccb542b2dff4b
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)

FetchContent_Declare(
    libopenmpt
    URL https://lib.openmpt.org/files/libopenmpt/src/libopenmpt-0.7.13+release.makefile.tar.gz
    URL_HASH SHA256=3184069109d1d43c52f1258218a82e550213c37d8e3bcb79a8375be4765eb68c
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)

FetchContent_Declare(
    libgme
    URL https://github.com/libgme/game-music-emu/archive/refs/tags/0.6.4.tar.gz
    URL_HASH SHA256=f2360feb5a32ace226c583df4faf6eff74145c81264aaea11e17a1af2f6f101a
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)

FetchContent_Declare(
    tinysoundfont
    URL https://github.com/schellingb/TinySoundFont/archive/a3621a19c6504885cd9583e6e26c35bc954fc8ec.tar.gz
    URL_HASH SHA256=50a8155445e1e06e1b26f8cc5280e914fe0f17b9d9ff87f39e7f18d0d5ff8ff4
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)

FetchContent_GetProperties(libraw)
if(NOT libraw_POPULATED)
    FetchContent_Populate(libraw)
endif()

FetchContent_GetProperties(libopenmpt)
if(NOT libopenmpt_POPULATED)
    FetchContent_Populate(libopenmpt)
endif()

FetchContent_GetProperties(libgme)
if(NOT libgme_POPULATED)
    FetchContent_Populate(libgme)
endif()

FetchContent_GetProperties(tinysoundfont)
if(NOT tinysoundfont_POPULATED)
    FetchContent_Populate(tinysoundfont)
endif()

# ==============================================================================
# 1. LibRaw 0.21.4 (16-bit linear sensor demosaicer + camera WB/matrix)
# Exact source list from LibRaw-0.21.4/Makefile.am (excludes libraw_cxx.cpp)
# ==============================================================================
set(LIBRAW_SOURCES
    ${libraw_SOURCE_DIR}/src/libraw_c_api.cpp
    ${libraw_SOURCE_DIR}/src/libraw_datastream.cpp
    ${libraw_SOURCE_DIR}/src/decoders/canon_600.cpp
    ${libraw_SOURCE_DIR}/src/decoders/crx.cpp
    ${libraw_SOURCE_DIR}/src/decoders/decoders_dcraw.cpp
    ${libraw_SOURCE_DIR}/src/decoders/decoders_libraw_dcrdefs.cpp
    ${libraw_SOURCE_DIR}/src/decoders/decoders_libraw.cpp
    ${libraw_SOURCE_DIR}/src/decoders/dng.cpp
    ${libraw_SOURCE_DIR}/src/decoders/fp_dng.cpp
    ${libraw_SOURCE_DIR}/src/decoders/fuji_compressed.cpp
    ${libraw_SOURCE_DIR}/src/decoders/generic.cpp
    ${libraw_SOURCE_DIR}/src/decoders/kodak_decoders.cpp
    ${libraw_SOURCE_DIR}/src/decoders/load_mfbacks.cpp
    ${libraw_SOURCE_DIR}/src/decoders/smal.cpp
    ${libraw_SOURCE_DIR}/src/decoders/unpack_thumb.cpp
    ${libraw_SOURCE_DIR}/src/decoders/unpack.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/aahd_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/ahd_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/dcb_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/dht_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/misc_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/demosaic/xtrans_demosaic.cpp
    ${libraw_SOURCE_DIR}/src/integration/dngsdk_glue.cpp
    ${libraw_SOURCE_DIR}/src/integration/rawspeed_glue.cpp
    ${libraw_SOURCE_DIR}/src/metadata/adobepano.cpp
    ${libraw_SOURCE_DIR}/src/metadata/canon.cpp
    ${libraw_SOURCE_DIR}/src/metadata/ciff.cpp
    ${libraw_SOURCE_DIR}/src/metadata/cr3_parser.cpp
    ${libraw_SOURCE_DIR}/src/metadata/epson.cpp
    ${libraw_SOURCE_DIR}/src/metadata/exif_gps.cpp
    ${libraw_SOURCE_DIR}/src/metadata/fuji.cpp
    ${libraw_SOURCE_DIR}/src/metadata/identify_tools.cpp
    ${libraw_SOURCE_DIR}/src/metadata/identify.cpp
    ${libraw_SOURCE_DIR}/src/metadata/kodak.cpp
    ${libraw_SOURCE_DIR}/src/metadata/leica.cpp
    ${libraw_SOURCE_DIR}/src/metadata/makernotes.cpp
    ${libraw_SOURCE_DIR}/src/metadata/mediumformat.cpp
    ${libraw_SOURCE_DIR}/src/metadata/minolta.cpp
    ${libraw_SOURCE_DIR}/src/metadata/misc_parsers.cpp
    ${libraw_SOURCE_DIR}/src/metadata/nikon.cpp
    ${libraw_SOURCE_DIR}/src/metadata/normalize_model.cpp
    ${libraw_SOURCE_DIR}/src/metadata/olympus.cpp
    ${libraw_SOURCE_DIR}/src/metadata/hasselblad_model.cpp
    ${libraw_SOURCE_DIR}/src/metadata/p1.cpp
    ${libraw_SOURCE_DIR}/src/metadata/pentax.cpp
    ${libraw_SOURCE_DIR}/src/metadata/samsung.cpp
    ${libraw_SOURCE_DIR}/src/metadata/sony.cpp
    ${libraw_SOURCE_DIR}/src/metadata/tiff.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/aspect_ratio.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/dcraw_process.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/mem_image.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/postprocessing_aux.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/postprocessing_utils_dcrdefs.cpp
    ${libraw_SOURCE_DIR}/src/postprocessing/postprocessing_utils.cpp
    ${libraw_SOURCE_DIR}/src/preprocessing/ext_preprocess.cpp
    ${libraw_SOURCE_DIR}/src/preprocessing/raw2image.cpp
    ${libraw_SOURCE_DIR}/src/preprocessing/subtract_black.cpp
    ${libraw_SOURCE_DIR}/src/tables/cameralist.cpp
    ${libraw_SOURCE_DIR}/src/tables/colorconst.cpp
    ${libraw_SOURCE_DIR}/src/tables/colordata.cpp
    ${libraw_SOURCE_DIR}/src/tables/wblists.cpp
    ${libraw_SOURCE_DIR}/src/utils/curves.cpp
    ${libraw_SOURCE_DIR}/src/utils/decoder_info.cpp
    ${libraw_SOURCE_DIR}/src/utils/init_close_utils.cpp
    ${libraw_SOURCE_DIR}/src/utils/open.cpp
    ${libraw_SOURCE_DIR}/src/utils/phaseone_processing.cpp
    ${libraw_SOURCE_DIR}/src/utils/read_utils.cpp
    ${libraw_SOURCE_DIR}/src/utils/thumb_utils.cpp
    ${libraw_SOURCE_DIR}/src/utils/utils_dcraw.cpp
    ${libraw_SOURCE_DIR}/src/utils/utils_libraw.cpp
    ${libraw_SOURCE_DIR}/src/write/apply_profile.cpp
    ${libraw_SOURCE_DIR}/src/write/file_write.cpp
    ${libraw_SOURCE_DIR}/src/write/tiff_writer.cpp
    ${libraw_SOURCE_DIR}/src/x3f/x3f_parse_process.cpp
    ${libraw_SOURCE_DIR}/src/x3f/x3f_utils_patched.cpp
)

add_library(libraw_static STATIC ${LIBRAW_SOURCES})
target_include_directories(libraw_static PUBLIC ${libraw_SOURCE_DIR})
target_compile_definitions(libraw_static PRIVATE LIBRAW_NODLL USE_ZLIB)
target_compile_options(libraw_static PRIVATE -pthread -w -O2 -fexceptions -frtti -fvisibility=hidden)

add_library(suite1337_raw SHARED suite1337_raw_jni.cpp)
target_include_directories(suite1337_raw PRIVATE ${libraw_SOURCE_DIR})
target_compile_definitions(suite1337_raw PRIVATE LIBRAW_NODLL)
target_compile_options(suite1337_raw PRIVATE -O2 -fexceptions -frtti)
target_link_libraries(suite1337_raw PRIVATE libraw_static ZLIB::ZLIB ${LOG_LIB} m)
target_link_options(suite1337_raw PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")

# ==============================================================================
# 2. libopenmpt 0.7.13 (Exact source list from build/android_ndk/Android.mk)
# ==============================================================================
set(OPENMPT_SOURCES
    ${libopenmpt_SOURCE_DIR}/include/minimp3/minimp3.c
    ${libopenmpt_SOURCE_DIR}/include/stb_vorbis/stb_vorbis.c
    ${libopenmpt_SOURCE_DIR}/common/ComponentManager.cpp
    ${libopenmpt_SOURCE_DIR}/common/Logging.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptFileIO.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptFileTemporary.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptFileType.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptPathString.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptRandom.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptStringBuffer.cpp
    ${libopenmpt_SOURCE_DIR}/common/mptTime.cpp
    ${libopenmpt_SOURCE_DIR}/common/Profiler.cpp
    ${libopenmpt_SOURCE_DIR}/common/serialization_utils.cpp
    ${libopenmpt_SOURCE_DIR}/common/version.cpp
    ${libopenmpt_SOURCE_DIR}/libopenmpt/libopenmpt_c.cpp
    ${libopenmpt_SOURCE_DIR}/libopenmpt/libopenmpt_cxx.cpp
    ${libopenmpt_SOURCE_DIR}/libopenmpt/libopenmpt_impl.cpp
    ${libopenmpt_SOURCE_DIR}/libopenmpt/libopenmpt_ext_impl.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/AudioCriticalSection.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ContainerMMCMP.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ContainerPP20.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ContainerUMX.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ContainerXPK.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Dlsbank.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Fastmix.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/InstrumentExtensions.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ITCompression.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ITTools.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_667.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_669.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_amf.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_ams.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_c67.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_dbm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_digi.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_dmf.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_dsm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_dsym.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_dtm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_far.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_fmt.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_gdm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_gt2.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_imf.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_it.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_itp.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/load_j2b.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mdl.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_med.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mid.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mo3.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mod.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mt2.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mtm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_mus_km.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_okt.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_plm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_psm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_ptm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_s3m.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_sfx.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_stm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_stp.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_symmod.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_ult.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_uax.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_wav.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_xm.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Load_xmf.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Message.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MIDIEvents.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MIDIMacros.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MixerLoops.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MixerSettings.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MixFuncTable.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ModChannel.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/modcommand.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ModInstrument.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ModSample.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/ModSequence.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/modsmp_ctrl.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/mod_specifications.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/MPEGFrame.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/OggStream.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/OPL.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Paula.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/patternContainer.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/pattern.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/RowVisitor.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/S3MTools.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormats.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatBRR.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatFLAC.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatMediaFoundation.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatMP3.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatOpus.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatSFZ.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleFormatVorbis.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SampleIO.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Sndfile.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Snd_flt.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Snd_fx.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Sndmix.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/SoundFilePlayConfig.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/UMXTools.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/UpgradeModule.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Tables.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/Tagging.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/TinyFFT.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/tuningCollection.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/tuning.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/WAVTools.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/WindowedFIR.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/XMTools.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/DigiBoosterEcho.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/DMOPlugin.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/DMOUtils.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Chorus.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Compressor.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Distortion.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Echo.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Flanger.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/Gargle.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/I3DL2Reverb.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/ParamEq.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/dmo/WavesReverb.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/LFOPlugin.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/PluginManager.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/PlugInterface.cpp
    ${libopenmpt_SOURCE_DIR}/soundlib/plugins/SymMODEcho.cpp
    ${libopenmpt_SOURCE_DIR}/sounddsp/AGC.cpp
    ${libopenmpt_SOURCE_DIR}/sounddsp/DSP.cpp
    ${libopenmpt_SOURCE_DIR}/sounddsp/EQ.cpp
    ${libopenmpt_SOURCE_DIR}/sounddsp/Reverb.cpp
)

add_library(openmpt_static STATIC ${OPENMPT_SOURCES})
target_include_directories(openmpt_static PUBLIC
    ${libopenmpt_SOURCE_DIR}
    ${libopenmpt_SOURCE_DIR}/src
    ${libopenmpt_SOURCE_DIR}/common
    ${libopenmpt_SOURCE_DIR}/include
)
target_compile_definitions(openmpt_static PRIVATE
    LIBOPENMPT_BUILD
    MPT_WITH_ZLIB
    MPT_WITH_MINIMP3
    MPT_WITH_STBVORBIS
)
target_compile_options(openmpt_static PRIVATE -fvisibility=hidden -w -O2)

# ==============================================================================
# 3. game-music-emu 0.6.4 (Nuked OPN2 YM2612, excluding GENS & MAME)
# ==============================================================================
file(GLOB GME_SOURCES
    "${libgme_SOURCE_DIR}/gme/*.cpp"
    "${libgme_SOURCE_DIR}/gme/ext/emu2413.c"
    "${libgme_SOURCE_DIR}/gme/ext/panning.c"
)
list(FILTER GME_SOURCES EXCLUDE REGEX "Ym2612_(GENS|MAME)\\.cpp$")

add_library(gme_static STATIC ${GME_SOURCES})
target_include_directories(gme_static PUBLIC
    ${libgme_SOURCE_DIR}
    ${libgme_SOURCE_DIR}/gme
)
target_compile_definitions(gme_static PRIVATE
    BLARGG_BUILD_DLL=0
    BLARGG_LITTLE_ENDIAN=1
    HAVE_ZLIB_H
    VGM_YM2612_NUKED
    USE_GME_AY
    USE_GME_GBS
    USE_GME_GYM
    USE_GME_HES
    USE_GME_KSS
    USE_GME_NSF
    USE_GME_NSFE
    USE_GME_SAP
    USE_GME_SPC
    USE_GME_VGM
)
target_compile_options(gme_static PRIVATE -fvisibility=hidden -w -O2 -fexceptions -frtti)

# ==============================================================================
# 4. Unified Synth JNI (libopenmpt + TinySoundFont/TML + libgme)
# ==============================================================================
add_library(suite1337_synth SHARED suite1337_synth_jni.cpp)
target_compile_definitions(suite1337_synth PRIVATE BLARGG_LITTLE_ENDIAN=1)
target_include_directories(suite1337_synth PRIVATE
    ${libopenmpt_SOURCE_DIR}
    ${libopenmpt_SOURCE_DIR}/include
    ${libgme_SOURCE_DIR}/gme
    ${tinysoundfont_SOURCE_DIR}
)
target_compile_options(suite1337_synth PRIVATE -O2 -fexceptions -frtti -w)
target_link_libraries(suite1337_synth PRIVATE openmpt_static gme_static ZLIB::ZLIB ${LOG_LIB} m)
target_link_options(suite1337_synth PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
