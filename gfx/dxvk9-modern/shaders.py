"""Generate and validate DXVK 2.6.2 embedded shaders for Vulkan 1.3."""
import pathlib
import subprocess
import sys

root = pathlib.Path(sys.argv[1]).resolve()
output = root / "generated"
output.mkdir(exist_ok=True)
count = 0
for directory in ("src/dxvk/shaders", "src/dxvk/hud/shaders", "src/d3d9/shaders"):
    shader_dir = root / directory
    if not shader_dir.is_dir():
        continue
    for shader in sorted(shader_dir.iterdir()):
        if shader.suffix not in (".comp", ".frag", ".vert", ".geom"):
            continue
        binary = output / (shader.stem + ".spv")
        header = output / (shader.stem + ".h")
        subprocess.run(["glslangValidator", "--quiet", "--target-env", "vulkan1.3",
                        str(shader), "-o", str(binary)], check=True)
        subprocess.run(["spirv-val", "--target-env", "vulkan1.3", str(binary)], check=True)
        subprocess.run(["glslangValidator", "--quiet", "--target-env", "vulkan1.3",
                        "--vn", shader.stem, str(shader), "-o", str(header)], check=True)
        count += 1
if not count:
    raise SystemExit("No DXVK 2.6.2 embedded shaders were generated")
print(f"{count} DXVK 2.6.2 shaders generated and validated for Vulkan 1.3")
