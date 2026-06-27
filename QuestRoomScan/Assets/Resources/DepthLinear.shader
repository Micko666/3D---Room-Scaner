Shader "RoomScan/DepthLinear"
{
    // Outputs Meta Environment Depth as LINEAR metric depth (meters) in R, for per-keyframe depth export.
    // 0 = no data. Pair the saved depth with its frame's _EnvironmentDepthReprojectionMatrices[0] (stored
    // in cameras.json) to unproject to world on the PC.
    Properties { _MainTex ("", 2D) = "white" {} }
    SubShader
    {
        Cull Off ZWrite Off ZTest Always
        Pass
        {
            CGPROGRAM
            #pragma vertex vert
            #pragma fragment frag
            #include "UnityCG.cginc"
            UNITY_DECLARE_TEX2DARRAY(_EnvironmentDepthTexture);
            float4 _EnvironmentDepthZBufferParams;

            struct appdata { float4 vertex : POSITION; float2 uv : TEXCOORD0; };
            struct v2f { float4 pos : SV_POSITION; float2 uv : TEXCOORD0; };
            v2f vert (appdata v) { v2f o; o.pos = UnityObjectToClipPos(v.vertex); o.uv = v.uv; return o; }

            float frag (v2f i) : SV_Target
            {
                float d = UNITY_SAMPLE_TEX2DARRAY(_EnvironmentDepthTexture, float3(i.uv, 0.0)).r;
                float ndc = d * 2.0 - 1.0;
                if (ndc >= 0.99999) return 0.0;                 // no data
                return (1.0 / (ndc + _EnvironmentDepthZBufferParams.y)) * _EnvironmentDepthZBufferParams.x;
            }
            ENDCG
        }
    }
}
