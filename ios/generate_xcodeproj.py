#!/usr/bin/env python3
"""Generate ios/ChessReview.xcodeproj/project.pbxproj for the Chess Review iOS app.

Run from repo root:  py -3 ios/generate_xcodeproj.py
Or on macOS after cloning: python3 ios/generate_xcodeproj.py && open ios/ChessReview.xcodeproj
"""
from __future__ import annotations

import os
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent
APP = ROOT / "ChessReview"
PROJ = ROOT / "ChessReview.xcodeproj"
BUNDLE_ID = "com.mission9lab.chessreview"
PRODUCT = "ChessReview"


def uid() -> str:
    return uuid.uuid4().hex[:24].upper()


def rel(path: Path) -> str:
    return path.relative_to(ROOT).as_posix()


def collect_files() -> tuple[list[Path], list[Path]]:
    sources: list[Path] = []
    resources: list[Path] = []
    for path in sorted(APP.rglob("*")):
        if not path.is_file():
            continue
        if path.name.startswith("."):
            continue
        if path.suffix == ".swift":
            sources.append(path)
        elif path.suffix.lower() in {".html", ".json", ".js", ".wasm", ".txt", ".png", ".svg", ".pgn"}:
            # Skip nested package junk if any
            if "node_modules" in path.parts:
                continue
            resources.append(path)
    return sources, resources


def main() -> None:
    sources, resources = collect_files()
    info_plist = ROOT / "Info.plist"

    # Stable-ish IDs for core objects
    project_id = uid()
    target_id = uid()
    sources_phase = uid()
    resources_phase = uid()
    frameworks_phase = uid()
    product_ref = uid()
    main_group = uid()
    products_group = uid()
    app_group = uid()
    sources_group = uid()
    resources_group = uid()
    build_config_list_project = uid()
    build_config_list_target = uid()
    debug_project = uid()
    release_project = uid()
    debug_target = uid()
    release_target = uid()

    file_entries: list[tuple[str, str, Path, str]] = []  # id, build_id, path, type

    def file_type(path: Path) -> str:
        return {
            ".swift": "sourcecode.swift",
            ".html": "text.html",
            ".json": "text.json",
            ".js": "sourcecode.javascript",
            ".wasm": "file",
            ".txt": "text",
            ".plist": "text.plist.xml",
            ".png": "image.png",
            ".svg": "text.xml",
            ".pgn": "text",
        }.get(path.suffix.lower(), "file")

    for path in sources:
        file_entries.append((uid(), uid(), path, "source"))
    for path in resources:
        file_entries.append((uid(), uid(), path, "resource"))

    info_id = uid()

    lines: list[str] = []
    w = lines.append

    w("// !$*UTF8*$!")
    w("{")
    w("\tarchiveVersion = 1;")
    w("\tclasses = {};")
    w("\tobjectVersion = 56;")
    w("\tobjects = {")
    w("")

    # PBXBuildFile
    w("/* Begin PBXBuildFile section */")
    for fid, bid, path, kind in file_entries:
        w(f"\t\t{bid} /* {path.name} in {'Sources' if kind == 'source' else 'Resources'} */ = {{isa = PBXBuildFile; fileRef = {fid} /* {path.name} */; }};")
    w("/* End PBXBuildFile section */")
    w("")

    # PBXFileReference
    w("/* Begin PBXFileReference section */")
    w(f"\t\t{product_ref} /* {PRODUCT}.app */ = {{isa = PBXFileReference; explicitFileType = wrapper.application; includeInIndex = 0; path = {PRODUCT}.app; sourceTree = BUILT_PRODUCTS_DIR; }};")
    w(f"\t\t{info_id} /* Info.plist */ = {{isa = PBXFileReference; lastKnownFileType = text.plist.xml; path = Info.plist; sourceTree = \"<group>\"; }};")
    for fid, bid, path, kind in file_entries:
        w(
            f"\t\t{fid} /* {path.name} */ = {{isa = PBXFileReference; lastKnownFileType = {file_type(path)}; "
            f'path = "{path.name}"; sourceTree = "<group>"; }};'
        )
    w("/* End PBXFileReference section */")
    w("")

    # Groups — flat lists under ChessReview for simplicity; Xcode still compiles correctly.
    # To preserve folder references for Resources/stockfish, use folder-like groups by parent.
    groups: dict[str, str] = {}  # rel dir -> group id
    groups[""] = app_group

    # Create group IDs for each unique parent under APP
    parents = set()
    for _, _, path, _ in file_entries:
        parent = path.parent.relative_to(APP).as_posix()
        if parent == ".":
            parent = ""
        while True:
            parents.add(parent)
            if not parent:
                break
            parent = str(Path(parent).parent).replace("\\", "/")
            if parent == ".":
                parent = ""

    for parent in sorted(parents, key=lambda p: (p.count("/"), p)):
        if parent not in groups:
            groups[parent] = uid()

    def children_of(parent_key: str) -> list[str]:
        """Return PBX group child lines for files and subgroups directly under parent_key."""
        out: list[str] = []
        # subgroups
        for key, gid in sorted(groups.items()):
            if not key:
                continue
            p = str(Path(key).parent).replace("\\", "/")
            if p == ".":
                p = ""
            if p == parent_key:
                name = Path(key).name
                out.append(f"\t\t\t\t{gid} /* {name} */,")
        # files
        for fid, _, path, _ in file_entries:
            p = path.parent.relative_to(APP).as_posix()
            if p == ".":
                p = ""
            if p == parent_key:
                out.append(f"\t\t\t\t{fid} /* {path.name} */,")
        return out

    w("/* Begin PBXGroup section */")
    w(f"\t\t{main_group} = {{")
    w("\t\t\tisa = PBXGroup;")
    w("\t\t\tchildren = (")
    w(f"\t\t\t\t{app_group} /* ChessReview */,")
    w(f"\t\t\t\t{info_id} /* Info.plist */,")
    w(f"\t\t\t\t{products_group} /* Products */,")
    w("\t\t\t);")
    w('\t\t\tsourceTree = "<group>";')
    w("\t\t};")
    w(f"\t\t{products_group} /* Products */ = {{")
    w("\t\t\tisa = PBXGroup;")
    w("\t\t\tchildren = (")
    w(f"\t\t\t\t{product_ref} /* {PRODUCT}.app */,")
    w("\t\t\t);")
    w("\t\t\tname = Products;")
    w('\t\t\tsourceTree = "<group>";')
    w("\t\t};")

    for key, gid in sorted(groups.items(), key=lambda kv: kv[0]):
        name = "ChessReview" if key == "" else Path(key).name
        path_line = 'path = ChessReview;' if key == "" else f'path = {Path(key).name};'
        w(f"\t\t{gid} /* {name} */ = {{")
        w("\t\t\tisa = PBXGroup;")
        w("\t\t\tchildren = (")
        for child in children_of(key):
            w(child)
        w("\t\t\t);")
        w(f"\t\t\t{path_line}")
        w('\t\t\tsourceTree = "<group>";')
        w("\t\t};")
    w("/* End PBXGroup section */")
    w("")

    # Native target
    w("/* Begin PBXNativeTarget section */")
    w(f"\t\t{target_id} /* {PRODUCT} */ = {{")
    w("\t\t\tisa = PBXNativeTarget;")
    w(f"\t\t\tbuildConfigurationList = {build_config_list_target} /* Build configuration list for PBXNativeTarget \"{PRODUCT}\" */;")
    w("\t\t\tbuildPhases = (")
    w(f"\t\t\t\t{sources_phase} /* Sources */,")
    w(f"\t\t\t\t{frameworks_phase} /* Frameworks */,")
    w(f"\t\t\t\t{resources_phase} /* Resources */,")
    w("\t\t\t);")
    w("\t\t\tbuildRules = (")
    w("\t\t\t);")
    w("\t\t\tdependencies = (")
    w("\t\t\t);")
    w(f"\t\t\tname = {PRODUCT};")
    w(f"\t\t\tproductName = {PRODUCT};")
    w(f"\t\t\tproductReference = {product_ref} /* {PRODUCT}.app */;")
    w('\t\t\tproductType = "com.apple.product-type.application";')
    w("\t\t};")
    w("/* End PBXNativeTarget section */")
    w("")

    # Project
    w("/* Begin PBXProject section */")
    w(f"\t\t{project_id} /* Project object */ = {{")
    w("\t\t\tisa = PBXProject;")
    w("\t\t\tattributes = {")
    w("\t\t\t\tBuildIndependentTargetsInParallel = 1;")
    w('\t\t\t\tLastSwiftUpdateCheck = 1500;')
    w("\t\t\t\tLastUpgradeCheck = 1500;")
    w("\t\t\t\tTargetAttributes = {")
    w(f"\t\t\t\t\t{target_id} = {{")
    w("\t\t\t\t\t\tCreatedOnToolsVersion = 15.0;")
    w("\t\t\t\t\t};")
    w("\t\t\t\t};")
    w("\t\t\t};")
    w(f"\t\t\tbuildConfigurationList = {build_config_list_project} /* Build configuration list for PBXProject \"{PRODUCT}\" */;")
    w('\t\t\tcompatibilityVersion = "Xcode 14.0";')
    w("\t\t\tdevelopmentRegion = en;")
    w("\t\t\thasScannedForEncodings = 0;")
    w("\t\t\tknownRegions = (")
    w("\t\t\t\ten,")
    w("\t\t\t\tBase,")
    w("\t\t\t\t\"zh-Hans\",")
    w("\t\t\t);")
    w(f"\t\t\tmainGroup = {main_group};")
    w(f"\t\t\tproductRefGroup = {products_group} /* Products */;")
    w('\t\t\tprojectDirPath = "";')
    w('\t\t\tprojectRoot = "";')
    w("\t\t\ttargets = (")
    w(f"\t\t\t\t{target_id} /* {PRODUCT} */,")
    w("\t\t\t);")
    w("\t\t};")
    w("/* End PBXProject section */")
    w("")

    # Sources / Resources / Frameworks phases
    w("/* Begin PBXSourcesBuildPhase section */")
    w(f"\t\t{sources_phase} /* Sources */ = {{")
    w("\t\t\tisa = PBXSourcesBuildPhase;")
    w("\t\t\tbuildActionMask = 2147483647;")
    w("\t\t\tfiles = (")
    for _, bid, path, kind in file_entries:
        if kind == "source":
            w(f"\t\t\t\t{bid} /* {path.name} in Sources */,")
    w("\t\t\t);")
    w("\t\t\trunOnlyForDeploymentPostprocessing = 0;")
    w("\t\t};")
    w("/* End PBXSourcesBuildPhase section */")
    w("")

    w("/* Begin PBXResourcesBuildPhase section */")
    w(f"\t\t{resources_phase} /* Resources */ = {{")
    w("\t\t\tisa = PBXResourcesBuildPhase;")
    w("\t\t\tbuildActionMask = 2147483647;")
    w("\t\t\tfiles = (")
    for _, bid, path, kind in file_entries:
        if kind == "resource":
            w(f"\t\t\t\t{bid} /* {path.name} in Resources */,")
    w("\t\t\t);")
    w("\t\t\trunOnlyForDeploymentPostprocessing = 0;")
    w("\t\t};")
    w("/* End PBXResourcesBuildPhase section */")
    w("")

    w("/* Begin PBXFrameworksBuildPhase section */")
    w(f"\t\t{frameworks_phase} /* Frameworks */ = {{")
    w("\t\t\tisa = PBXFrameworksBuildPhase;")
    w("\t\t\tbuildActionMask = 2147483647;")
    w("\t\t\tfiles = (")
    w("\t\t\t);")
    w("\t\t\trunOnlyForDeploymentPostprocessing = 0;")
    w("\t\t};")
    w("/* End PBXFrameworksBuildPhase section */")
    w("")

    # Build configs
    def project_xcconfig(cfg_id: str, name: str) -> None:
        w(f"\t\t{cfg_id} /* {name} */ = {{")
        w("\t\t\tisa = XCBuildConfiguration;")
        w("\t\t\tbuildSettings = {")
        w("\t\t\t\tALWAYS_SEARCH_USER_PATHS = NO;")
        w("\t\t\t\tCLANG_ENABLE_MODULES = YES;")
        w("\t\t\t\tCLANG_ENABLE_OBJC_ARC = YES;")
        w('\t\t\t\tCOPY_PHASE_STRIP = NO;')
        w(f'\t\t\t\tDEBUG_INFORMATION_FORMAT = "{"dwarf" if name == "Debug" else "dwarf-with-dsym"}";')
        w("\t\t\t\tENABLE_STRICT_OBJC_MSGSEND = YES;")
        if name == "Debug":
            w("\t\t\t\tENABLE_TESTABILITY = YES;")
            w("\t\t\t\tGCC_DYNAMIC_NO_PIC = NO;")
            w("\t\t\t\tGCC_OPTIMIZATION_LEVEL = 0;")
            w("\t\t\t\tONLY_ACTIVE_ARCH = YES;")
            w("\t\t\t\tSWIFT_ACTIVE_COMPILATION_CONDITIONS = DEBUG;")
            w("\t\t\t\tSWIFT_OPTIMIZATION_LEVEL = \"-Onone\";")
        else:
            w("\t\t\t\tSWIFT_COMPILATION_MODE = wholemodule;")
            w("\t\t\t\tVALIDATE_PRODUCT = YES;")
        w("\t\t\t\tIPHONEOS_DEPLOYMENT_TARGET = 17.0;")
        w("\t\t\t\tSDKROOT = iphoneos;")
        w('\t\t\t\tSWIFT_VERSION = 5.0;')
        w("\t\t\t};")
        w(f'\t\t\tname = {name};')
        w("\t\t};")

    def target_xcconfig(cfg_id: str, name: str) -> None:
        w(f"\t\t{cfg_id} /* {name} */ = {{")
        w("\t\t\tisa = XCBuildConfiguration;")
        w("\t\t\tbuildSettings = {")
        w("\t\t\t\tCODE_SIGN_STYLE = Automatic;")
        w('\t\t\t\tCURRENT_PROJECT_VERSION = 1;')
        w("\t\t\t\tDEVELOPMENT_TEAM = \"\";")
        w("\t\t\t\tENABLE_PREVIEWS = YES;")
        w("\t\t\t\tGENERATE_INFOPLIST_FILE = NO;")
        w("\t\t\t\tINFOPLIST_FILE = Info.plist;")
        w(f'\t\t\t\tPRODUCT_BUNDLE_IDENTIFIER = {BUNDLE_ID};')
        w(f'\t\t\t\tPRODUCT_NAME = "$(TARGET_NAME)";')
        w('\t\t\t\tSUPPORTS_MACCATALYST = NO;')
        w('\t\t\t\tTARGETED_DEVICE_FAMILY = "1,2";')
        w('\t\t\t\tLD_RUNPATH_SEARCH_PATHS = (')
        w('\t\t\t\t\t"$(inherited)",')
        w('\t\t\t\t\t"@executable_path/Frameworks",')
        w("\t\t\t\t);")
        w("\t\t\t\tMARKETING_VERSION = 1.0;")
        w("\t\t\t};")
        w(f'\t\t\tname = {name};')
        w("\t\t};")

    w("/* Begin XCBuildConfiguration section */")
    project_xcconfig(debug_project, "Debug")
    project_xcconfig(release_project, "Release")
    target_xcconfig(debug_target, "Debug")
    target_xcconfig(release_target, "Release")
    w("/* End XCBuildConfiguration section */")
    w("")

    w("/* Begin XCConfigurationList section */")
    w(f"\t\t{build_config_list_project} /* Build configuration list for PBXProject \"{PRODUCT}\" */ = {{")
    w("\t\t\tisa = XCConfigurationList;")
    w("\t\t\tbuildConfigurations = (")
    w(f"\t\t\t\t{debug_project} /* Debug */,")
    w(f"\t\t\t\t{release_project} /* Release */,")
    w("\t\t\t);")
    w("\t\t\tdefaultConfigurationIsVisible = 0;")
    w('\t\t\tdefaultConfigurationName = Release;')
    w("\t\t};")
    w(f"\t\t{build_config_list_target} /* Build configuration list for PBXNativeTarget \"{PRODUCT}\" */ = {{")
    w("\t\t\tisa = XCConfigurationList;")
    w("\t\t\tbuildConfigurations = (")
    w(f"\t\t\t\t{debug_target} /* Debug */,")
    w(f"\t\t\t\t{release_target} /* Release */,")
    w("\t\t\t);")
    w("\t\t\tdefaultConfigurationIsVisible = 0;")
    w('\t\t\tdefaultConfigurationName = Release;')
    w("\t\t};")
    w("/* End XCConfigurationList section */")
    w("\t};")
    w(f"\trootObject = {project_id} /* Project object */;")
    w("}")

    PROJ.mkdir(parents=True, exist_ok=True)
    out = PROJ / "project.pbxproj"
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {out}")
    print(f"  sources: {len(sources)}")
    print(f"  resources: {len(resources)}")
    for p in sources:
        print(f"   S {rel(p)}")
    for p in resources:
        print(f"   R {rel(p)}")

    # Shared scheme (BlueprintIdentifier must match native target id above).
    scheme_dir = PROJ / "xcshareddata" / "xcschemes"
    scheme_dir.mkdir(parents=True, exist_ok=True)
    scheme = f"""<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion = "1500" version = "1.7">
   <BuildAction parallelizeBuildables = "YES" buildImplicitDependencies = "YES">
      <BuildActionEntries>
         <BuildActionEntry buildForTesting = "YES" buildForRunning = "YES" buildForProfiling = "YES" buildForArchiving = "YES" buildForAnalyzing = "YES">
            <BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{target_id}" BuildableName = "{PRODUCT}.app" BlueprintName = "{PRODUCT}" ReferencedContainer = "container:{PRODUCT}.xcodeproj">
            </BuildableReference>
         </BuildActionEntry>
      </BuildActionEntries>
   </BuildAction>
   <TestAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" shouldUseLaunchSchemeArgsEnv = "YES" shouldAutocreateTestPlan = "YES">
   </TestAction>
   <LaunchAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" launchStyle = "0" useCustomWorkingDirectory = "NO" ignoresPersistentStateOnLaunch = "NO" debugDocumentVersioning = "YES" debugServiceExtension = "internal" allowLocationSimulation = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         <BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{target_id}" BuildableName = "{PRODUCT}.app" BlueprintName = "{PRODUCT}" ReferencedContainer = "container:{PRODUCT}.xcodeproj">
         </BuildableReference>
      </BuildableProductRunnable>
   </LaunchAction>
   <ProfileAction buildConfiguration = "Release" shouldUseLaunchSchemeArgsEnv = "YES" savedToolIdentifier = "" useCustomWorkingDirectory = "NO" debugDocumentVersioning = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         <BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{target_id}" BuildableName = "{PRODUCT}.app" BlueprintName = "{PRODUCT}" ReferencedContainer = "container:{PRODUCT}.xcodeproj">
         </BuildableReference>
      </BuildableProductRunnable>
   </ProfileAction>
   <AnalyzeAction buildConfiguration = "Debug">
   </AnalyzeAction>
   <ArchiveAction buildConfiguration = "Release" revealArchiveInOrganizer = "YES">
   </ArchiveAction>
</Scheme>
"""
    scheme_path = scheme_dir / f"{PRODUCT}.xcscheme"
    scheme_path.write_text(scheme, encoding="utf-8")
    print(f"Wrote {scheme_path}")


if __name__ == "__main__":
    main()
