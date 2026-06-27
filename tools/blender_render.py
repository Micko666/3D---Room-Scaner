# Headless Blender render of a textured OBJ. Frames the camera from the average keyframe
# viewpoint (so the textured side faces us) and renders with Cycles (CPU, reliable headless).
# Run: blender --background --python tools/blender_render.py -- <textured.obj> <cameras.json> <out.png>
import bpy, sys, os, json, math, mathutils

argv = sys.argv[sys.argv.index("--") + 1:]
objpath, camjson, outpath = argv[0], argv[1], argv[2]

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.wm.obj_import(filepath=objpath)
meshes = [o for o in bpy.context.scene.objects if o.type == 'MESH']

# Show textures UNLIT (emission) so the photo detail is fully visible / readable.
for mat in bpy.data.materials:
    if not mat.use_nodes:
        continue
    nt = mat.node_tree
    img_node = next((n for n in nt.nodes if n.type == 'TEX_IMAGE'), None)
    out = next((n for n in nt.nodes if n.type == 'OUTPUT_MATERIAL'), None)
    if out is None:
        out = nt.nodes.new('ShaderNodeOutputMaterial')
    emi = nt.nodes.new('ShaderNodeEmission')
    if img_node is not None:
        nt.links.new(img_node.outputs['Color'], emi.inputs['Color'])
    else:
        emi.inputs['Color'].default_value = (0.55, 0.57, 0.6, 1)
    nt.links.new(emi.outputs['Emission'], out.inputs['Surface'])

# bounding box / center (world)
mn = mathutils.Vector((1e9, 1e9, 1e9)); mx = mathutils.Vector((-1e9, -1e9, -1e9))
for o in meshes:
    for c in o.bound_box:
        w = o.matrix_world @ mathutils.Vector(c)
        for i in range(3):
            mn[i] = min(mn[i], w[i]); mx[i] = max(mx[i], w[i])
center = (mn + mx) / 2.0
diag = (mx - mn).length

# average keyframe position (Unity space -> obj space is Z-negated)
cams = json.load(open(camjson))
if cams:
    ap = mathutils.Vector((0, 0, 0))
    for c in cams:
        p = c["pos"]; ap += mathutils.Vector((p[0], p[1], -p[2]))
    ap /= len(cams)
    d = (ap - center)
    if d.length < 1e-3:
        d = mathutils.Vector((0, 0.3, 1))
    campos = center + d.normalized() * max(diag * 0.8, d.length * 0.9)
else:
    campos = center + mathutils.Vector((diag, diag * 0.4, diag))

cam_data = bpy.data.cameras.new("cam"); cam = bpy.data.objects.new("cam", cam_data)
bpy.context.scene.collection.objects.link(cam); bpy.context.scene.camera = cam
cam.location = campos
cam.rotation_euler = (center - campos).to_track_quat('-Z', 'Y').to_euler()

# light + world
sun_d = bpy.data.lights.new("sun", 'SUN'); sun_d.energy = 4.0
sun = bpy.data.objects.new("sun", sun_d); bpy.context.scene.collection.objects.link(sun)
sun.rotation_euler = (math.radians(55), math.radians(15), math.radians(40))
world = bpy.data.worlds.new("w"); bpy.context.scene.world = world; world.use_nodes = True
world.node_tree.nodes["Background"].inputs[0].default_value = (0.08, 0.08, 0.09, 1)
world.node_tree.nodes["Background"].inputs[1].default_value = 0.6

sc = bpy.context.scene
sc.render.engine = 'CYCLES'
try:
    sc.cycles.device = 'CPU'; sc.cycles.samples = 48
except Exception:
    pass
# show textures unshaded-ish: keep materials, render
sc.render.resolution_x = 1200; sc.render.resolution_y = 700
sc.render.film_transparent = False
sc.render.filepath = outpath
bpy.ops.render.render(write_still=True)
print("RENDERED", outpath)
