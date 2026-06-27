Shader "RoomScan/TSDFLit"
{
    // Semi-transparent, double-sided, lit by per-vertex COVERAGE colors (red=unseen -> green=covered),
    // so the user sees which surfaces still need more keyframes. Built-in render pipeline.
    Properties { _Alpha ("Alpha", Range(0,1)) = 0.72 }
    SubShader
    {
        Tags { "RenderType"="Transparent" "Queue"="Transparent" }
        Blend SrcAlpha OneMinusSrcAlpha
        ZWrite On
        Cull Off
        Pass
        {
            CGPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "UnityCG.cginc"

            float _Alpha;
            struct appdata { float4 vertex : POSITION; float3 normal : NORMAL; fixed4 color : COLOR; };
            struct v2f { float4 pos : SV_POSITION; float3 wn : TEXCOORD0; fixed4 color : COLOR; };

            v2f vert (appdata v)
            {
                v2f o;
                o.pos = UnityObjectToClipPos(v.vertex);
                o.wn = UnityObjectToWorldNormal(v.normal);
                o.color = v.color;
                return o;
            }

            fixed4 frag (v2f i, fixed facing : VFACE) : SV_Target
            {
                float3 n = normalize(i.wn) * sign(facing);
                float3 L = normalize(float3(0.3, 1.0, 0.4));
                float ndl = saturate(dot(n, L)) * 0.5 + 0.5;     // keep coverage color readable
                return fixed4(i.color.rgb * ndl, _Alpha);
            }
            ENDCG
        }
    }
}
