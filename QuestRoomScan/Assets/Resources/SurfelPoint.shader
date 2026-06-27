Shader "RoomScan/SurfelPoint"
{
    // Draws vertex-colored points as enlarged splats (PSIZE) so the dense surface looks filled.
    Properties { _Size ("Point Size", Float) = 9 }
    SubShader
    {
        Tags { "RenderType"="Opaque" "Queue"="Geometry" }
        Cull Off
        Pass
        {
            CGPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "UnityCG.cginc"

            float _Size;
            struct appdata { float4 vertex : POSITION; fixed4 color : COLOR; };
            struct v2f { float4 pos : SV_POSITION; fixed4 color : COLOR; float size : PSIZE; };

            v2f vert (appdata v)
            {
                v2f o;
                o.pos = UnityObjectToClipPos(v.vertex);
                o.color = v.color;
                o.size = _Size;
                return o;
            }
            fixed4 frag (v2f i) : SV_Target { return fixed4(i.color.rgb, 1.0); }
            ENDCG
        }
    }
}
